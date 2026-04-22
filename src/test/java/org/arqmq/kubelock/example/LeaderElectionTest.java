package org.arqmq.kubelock.example;

import io.kubernetes.client.extended.leaderelection.LeaderElectionConfig;
import io.kubernetes.client.extended.leaderelection.LeaderElector;
import io.kubernetes.client.extended.leaderelection.Lock;
import io.kubernetes.client.extended.leaderelection.resourcelock.LeaseLock;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.Configuration;
import io.kubernetes.client.openapi.apis.CoordinationV1Api;
import io.kubernetes.client.openapi.apis.RbacAuthorizationV1Api;
import io.kubernetes.client.openapi.models.V1Lease;
import io.kubernetes.client.util.ClientBuilder;
import io.kubernetes.client.util.KubeConfig;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.k3s.K3sContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test for Kubernetes Leader Election using K3s via Testcontainers.
 *
 * This test:
 * 1. Starts a K3s cluster in Docker
 * 2. Applies RBAC permissions from leader-election-rbac.yaml
 * 3. Runs leader election logic
 * 4. Validates the lease is created and leadership is acquired
 */
public class LeaderElectionTest {

    private static K3sContainer k3s;
    private static ApiClient client;
    private static final String NAMESPACE = "default";
    private static final String LEASE_NAME = "mytest.io";
    private static final String IDENTITY = "test-pod-1";

    @BeforeAll
    static void setUp() throws Exception {
        // Start K3s container
        k3s = new K3sContainer(DockerImageName.parse("rancher/k3s:v1.27.4-k3s1"))
                .waitingFor(Wait.forLogMessage(".*Node controller sync successful.*", 1));
        k3s.start();

        // Get kubeconfig and create client
        String kubeConfigYaml = k3s.getKubeConfigYaml();
        client = ClientBuilder.kubeconfig(KubeConfig.loadKubeConfig(new StringReader(kubeConfigYaml))).build();
        Configuration.setDefaultApiClient(client);

        // Apply RBAC from leader-election-rbac.yaml
        applyRBAC();
    }

    @AfterAll
    static void tearDown() {
        if (k3s != null) {
            k3s.stop();
        }
    }

    private static void applyRBAC() throws Exception {
        System.out.println("Applying RBAC configuration...");

        // Copy RBAC file into container and apply
        k3s.copyFileToContainer(
            org.testcontainers.utility.MountableFile.forHostPath("leader-election-rbac.yaml"),
            "/tmp/rbac.yaml"
        );

        // Use kubectl apply
        k3s.execInContainer("kubectl", "apply", "-f", "/tmp/rbac.yaml");

        // Wait a bit for RBAC to be ready
        Thread.sleep(2000);

        System.out.println("RBAC applied successfully");
    }

    @Test
    void testLeaderElectionAcquiresLease() throws Exception {
        System.out.println("Starting leader election test...");

        // Latch to wait for leadership to be acquired
        CountDownLatch leadershipAcquired = new CountDownLatch(1);
        AtomicBoolean isLeader = new AtomicBoolean(false);
        AtomicBoolean shouldStop = new AtomicBoolean(false);

        // Create leader election lock
        Lock lock = new LeaseLock(NAMESPACE, LEASE_NAME, IDENTITY);

        // Configure leader election
        LeaderElectionConfig config = new LeaderElectionConfig(
            lock,
            Duration.ofSeconds(15),  // leaseDuration
            Duration.ofSeconds(10),  // renewDeadline
            Duration.ofSeconds(2)    // retryPeriod
        );

        LeaderElector leaderElector = new LeaderElector(config);

        // Define callbacks
        Runnable onStartedLeading = () -> {
            System.out.println("✓ Leadership acquired!");
            isLeader.set(true);
            leadershipAcquired.countDown();

            // Keep running while leader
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

        // Run leader election in background thread
        Thread electionThread = new Thread(() -> {
            leaderElector.run(onStartedLeading, onStoppedLeading, onNewLeader);
        });
        electionThread.setDaemon(true);
        electionThread.start();

        // Wait for leadership to be acquired (with timeout)
        boolean acquired = leadershipAcquired.await(30, TimeUnit.SECONDS);
        assertTrue(acquired, "Leadership should be acquired within 30 seconds");
        assertTrue(isLeader.get(), "Should be the leader");

        // Validate the lease resource exists in Kubernetes
        validateLease();

        // Stop the leader election
        shouldStop.set(true);
        electionThread.interrupt();
        electionThread.join(5000);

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

    @Test
    void testMultipleInstancesOnlyOneLeader() throws Exception {
        System.out.println("Testing multiple instances competing for leadership...");

        CountDownLatch firstLeaderAcquired = new CountDownLatch(1);
        AtomicBoolean instance1IsLeader = new AtomicBoolean(false);
        AtomicBoolean instance2IsLeader = new AtomicBoolean(false);
        AtomicBoolean shouldStop = new AtomicBoolean(false);

        // Start two instances competing for leadership
        Thread instance1 = startLeaderElectionInstance("test-pod-1", () -> {
            instance1IsLeader.set(true);
            firstLeaderAcquired.countDown();
        }, () -> {
            instance1IsLeader.set(false);
        }, shouldStop);

        Thread instance2 = startLeaderElectionInstance("test-pod-2", () -> {
            instance2IsLeader.set(true);
            firstLeaderAcquired.countDown();
        }, () -> {
            instance2IsLeader.set(false);
        }, shouldStop);

        // Wait for a leader to be elected
        boolean acquired = firstLeaderAcquired.await(30, TimeUnit.SECONDS);
        assertTrue(acquired, "A leader should be elected within 30 seconds");

        // Give it a moment to stabilize
        Thread.sleep(3000);

        // Verify only one is leader
        boolean onlyOneLeader = instance1IsLeader.get() ^ instance2IsLeader.get();
        assertTrue(onlyOneLeader, "Only one instance should be leader");

        System.out.println("✓ Instance 1 is leader: " + instance1IsLeader.get());
        System.out.println("✓ Instance 2 is leader: " + instance2IsLeader.get());

        // Cleanup
        shouldStop.set(true);
        instance1.interrupt();
        instance2.interrupt();
        instance1.join(5000);
        instance2.join(5000);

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
