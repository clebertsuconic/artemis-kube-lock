package org.arqmq.kubelock.example;

import io.kubernetes.client.extended.leaderelection.LeaderElectionConfig;
import io.kubernetes.client.extended.leaderelection.LeaderElector;
import io.kubernetes.client.extended.leaderelection.Lock;
import io.kubernetes.client.extended.leaderelection.resourcelock.LeaseLock;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.Configuration;
import io.kubernetes.client.openapi.apis.CoordinationV1Api;
import io.kubernetes.client.openapi.models.V1Lease;
import io.kubernetes.client.util.ClientBuilder;
import io.kubernetes.client.util.KubeConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.FileReader;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Manual integration test for Kubernetes Leader Election.
 *
 * This test requires a running K3s cluster. To set it up:
 * 1. Run: ./start-k3s-for-test.sh
 * 2. Run test with: KUBECONFIG=/tmp/k3s-kubeconfig.yaml mvn test -Dtest=LeaderElectionManualTest
 *
 * Or simply set KUBECONFIG environment variable before running tests.
 */
@EnabledIfEnvironmentVariable(named = "KUBECONFIG", matches = ".*")
public class LeaderElectionManualTest {

    private static ApiClient client;
    private static final String NAMESPACE = "default";
    private static final String LEASE_NAME = "manual-test.io";
    private static final String IDENTITY = "test-pod-manual";

    @BeforeAll
    static void setUp() throws Exception {
        // Load kubeconfig from environment variable
        String kubeconfigPath = System.getenv("KUBECONFIG");
        if (kubeconfigPath == null) {
            kubeconfigPath = System.getProperty("user.home") + "/.kube/config";
        }

        System.out.println("Using kubeconfig: " + kubeconfigPath);
        client = ClientBuilder.kubeconfig(KubeConfig.loadKubeConfig(new FileReader(kubeconfigPath))).build();
        Configuration.setDefaultApiClient(client);
    }

    @Test
    void testLeaderElectionAcquiresLease() throws Exception {
        System.out.println("Starting leader election test...");

        CountDownLatch leadershipAcquired = new CountDownLatch(1);
        AtomicBoolean isLeader = new AtomicBoolean(false);
        AtomicBoolean shouldStop = new AtomicBoolean(false);

        Lock lock = new LeaseLock(NAMESPACE, LEASE_NAME, IDENTITY);

        LeaderElectionConfig config = new LeaderElectionConfig(
            lock,
            Duration.ofSeconds(15),
            Duration.ofSeconds(10),
            Duration.ofSeconds(2)
        );

        LeaderElector leaderElector = new LeaderElector(config);

        Runnable onStartedLeading = () -> {
            System.out.println("✓ Leadership acquired!");
            isLeader.set(true);
            leadershipAcquired.countDown();

            while (!shouldStop.get()) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        };

        Runnable onStoppedLeading = () -> {
            System.out.println("Leadership lost");
            isLeader.set(false);
        };

        java.util.function.Consumer<String> onNewLeader = newLeader -> {
            System.out.println("New leader: " + newLeader);
        };

        Thread electionThread = new Thread(() -> {
            leaderElector.run(onStartedLeading, onStoppedLeading, onNewLeader);
        });
        electionThread.setDaemon(true);
        electionThread.start();

        boolean acquired = leadershipAcquired.await(30, TimeUnit.SECONDS);
        assertTrue(acquired, "Leadership should be acquired within 30 seconds");
        assertTrue(isLeader.get(), "Should be the leader");

        validateLease();

        shouldStop.set(true);
        electionThread.interrupt();
        electionThread.join(5000);

        cleanupLease();

        System.out.println("✓ Test completed successfully!");
    }

    private void validateLease() throws ApiException {
        System.out.println("Validating lease in Kubernetes...");

        CoordinationV1Api api = new CoordinationV1Api(client);
        V1Lease lease = api.readNamespacedLease(LEASE_NAME, NAMESPACE).execute();

        assertNotNull(lease, "Lease should exist");
        assertNotNull(lease.getSpec(), "Lease spec should exist");
        assertNotNull(lease.getSpec().getHolderIdentity(), "Lease should have holder identity");
        assertEquals(IDENTITY, lease.getSpec().getHolderIdentity(),
            "Lease holder should be our identity");

        System.out.println("✓ Lease validated:");
        System.out.println("  - Name: " + lease.getMetadata().getName());
        System.out.println("  - Namespace: " + lease.getMetadata().getNamespace());
        System.out.println("  - Holder: " + lease.getSpec().getHolderIdentity());
        System.out.println("  - Acquire Time: " + lease.getSpec().getAcquireTime());
        System.out.println("  - Renew Time: " + lease.getSpec().getRenewTime());
    }

    private void cleanupLease() {
        try {
            CoordinationV1Api api = new CoordinationV1Api(client);
            api.deleteNamespacedLease(LEASE_NAME, NAMESPACE).execute();
            System.out.println("✓ Lease cleaned up");
        } catch (Exception e) {
            System.out.println("Note: Could not cleanup lease (may not exist): " + e.getMessage());
        }
    }

    @Test
    void testMultipleInstancesOnlyOneLeader() throws Exception {
        System.out.println("Testing multiple instances competing for leadership...");

        CountDownLatch firstLeaderAcquired = new CountDownLatch(1);
        AtomicBoolean instance1IsLeader = new AtomicBoolean(false);
        AtomicBoolean instance2IsLeader = new AtomicBoolean(false);
        AtomicBoolean shouldStop = new AtomicBoolean(false);

        Thread instance1 = startLeaderElectionInstance("manual-pod-1", () -> {
            instance1IsLeader.set(true);
            firstLeaderAcquired.countDown();
        }, () -> {
            instance1IsLeader.set(false);
        }, shouldStop);

        Thread instance2 = startLeaderElectionInstance("manual-pod-2", () -> {
            instance2IsLeader.set(true);
            firstLeaderAcquired.countDown();
        }, () -> {
            instance2IsLeader.set(false);
        }, shouldStop);

        boolean acquired = firstLeaderAcquired.await(30, TimeUnit.SECONDS);
        assertTrue(acquired, "A leader should be elected within 30 seconds");

        Thread.sleep(3000);

        boolean onlyOneLeader = instance1IsLeader.get() ^ instance2IsLeader.get();
        assertTrue(onlyOneLeader, "Only one instance should be leader");

        System.out.println("✓ Instance 1 is leader: " + instance1IsLeader.get());
        System.out.println("✓ Instance 2 is leader: " + instance2IsLeader.get());

        shouldStop.set(true);
        instance1.interrupt();
        instance2.interrupt();
        instance1.join(5000);
        instance2.join(5000);

        cleanupLease();

        System.out.println("✓ Multiple instance test completed successfully!");
    }

    private Thread startLeaderElectionInstance(
            String identity,
            Runnable onBecameLeader,
            Runnable onLostLeadership,
            AtomicBoolean shouldStop) {

        Thread thread = new Thread(() -> {
            Lock lock = new LeaseLock(NAMESPACE, LEASE_NAME, identity);
            LeaderElectionConfig config = new LeaderElectionConfig(
                lock,
                Duration.ofSeconds(15),
                Duration.ofSeconds(10),
                Duration.ofSeconds(2)
            );

            LeaderElector elector = new LeaderElector(config);

            Runnable onStartedLeading = () -> {
                onBecameLeader.run();
                while (!shouldStop.get()) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            };

            elector.run(onStartedLeading, onLostLeadership, newLeader -> {
                System.out.println(identity + " sees new leader: " + newLeader);
            });
        });

        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
