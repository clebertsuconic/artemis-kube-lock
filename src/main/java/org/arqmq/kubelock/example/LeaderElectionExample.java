package org.arqmq.kubelock.example;

import io.kubernetes.client.extended.leaderelection.LeaderElectionConfig;
import io.kubernetes.client.extended.leaderelection.LeaderElector;
import io.kubernetes.client.extended.leaderelection.Lock;
import io.kubernetes.client.extended.leaderelection.resourcelock.LeaseLock;
import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.Configuration;
import io.kubernetes.client.util.Config;

import java.time.Duration;

/**
 * Java implementation of Kubernetes Leader Election using Leases.
 *
 * This mirrors the Go controller-runtime leader election behavior seen in the operator's main.go:
 * - Uses Lease resources from coordination.k8s.io/v1 API
 * - Configurable lease duration, renew deadline, and retry period
 * - Runs callbacks when leadership is acquired/lost
 *
 * How it works:
 * 1. Multiple pods run this code simultaneously
 * 2. They compete to acquire a Lease resource in Kubernetes
 * 3. Only one pod becomes the leader and runs the business logic
 * 4. The leader renews the lease periodically
 * 5. If the leader crashes, another pod takes over
 *
 * RBAC Required:
 * - Permissions on coordination.k8s.io/leases: get, list, watch, create, update, patch, delete
 * - Permissions on configmaps and events
 */
public class LeaderElectionExample {

    public static void main(String[] args) throws Exception {
        // Configuration matching the Go operator's settings
        String namespace = System.getenv("OPERATOR_NAMESPACE");
        if (namespace == null || namespace.isEmpty()) {
            namespace = "default";
        }

        String leaderElectionId = "mytest.io"; // Same as operator main.go:192
        final String identity = System.getenv("POD_NAME"); // Must be unique per pod
        final String podIdentity;
        if (identity == null || identity.isEmpty()) {
            podIdentity = java.net.InetAddress.getLocalHost().getHostName();
        } else {
            podIdentity = identity;
        }

        // Initialize Kubernetes client

        ApiClient client = Config.defaultClient();
        Configuration.setDefaultApiClient(client);

        // Create leader election
        LeaderElector leaderElector = createLeaderElector(
            namespace,
            leaderElectionId,
            podIdentity
        );

        // Define callbacks
        Runnable onStartedLeading = () -> {
            System.out.println("Started leading - this instance is now the leader");
            // Start your controller/reconciler logic here
            runAsLeader();
        };

        Runnable onStoppedLeading = () -> {
            System.out.println("Stopped leading - lost leadership");
            // Clean up and exit (leader election lost)
            System.exit(0);
        };

        java.util.function.Consumer<String> onNewLeader = newLeader -> {
            if (podIdentity.equals(newLeader)) {
                System.out.println("I am the new leader: " + newLeader);
            } else {
                System.out.println("New leader elected: " + newLeader);
            }
        };

        // Start leader election (blocking)
        System.out.println("Starting leader election for identity: " + podIdentity);
        leaderElector.run(onStartedLeading, onStoppedLeading, onNewLeader);
    }

    private static LeaderElector createLeaderElector(
            String namespace,
            String leaderElectionId,
            String identity) {

        // Create a Lease-based lock (preferred over ConfigMap)
        // This creates/updates a Lease resource in coordination.k8s.io/v1
        // The Lease contains:
        // - holderIdentity: which pod is the current leader
        // - acquireTime: when leadership was acquired
        // - renewTime: last time the leader renewed the lease
        Lock lock = new LeaseLock(
            namespace,
            leaderElectionId,
            identity
        );

        // Configure leader election with same timings as Go operator (main.go:180-194)
        LeaderElectionConfig config = new LeaderElectionConfig(
            lock,
            Duration.ofSeconds(4),  // leaseDuration - how long the leader holds the lock
            Duration.ofSeconds(2),  // renewDeadline - how long leader has to renew before giving up
            Duration.ofSeconds(1)    // retryPeriod - how often non-leaders retry
        );

        return new LeaderElector(config);
    }

    private static void runAsLeader() {
        // This is where your actual business logic runs
        // In the Go operator, this is where mgr.Start() runs the controllers
        System.out.println("Running as leader - starting reconciliation loops");

        // IMPORTANT: This method MUST block while we're the leader
        // The LeaderElector expects onStartedLeading callback to block
        // If we return immediately, the leader election state machine breaks
        while (true) {
            try {
                System.out.println("Leader is running...");
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                System.out.println("Leader loop interrupted - shutting down");
                Thread.currentThread().interrupt();
                break;
            }
        }
    }
}
