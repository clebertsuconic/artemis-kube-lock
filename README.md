# Kubernetes Leader Election Demo

This project demonstrates how to implement Kubernetes leader election in Java, mirroring the pattern used in the ArtemisCloud operator (written in Go).

## How It Works

Leader election is **NOT a REST endpoint** - it's a distributed locking mechanism using Kubernetes resources:

1. **Lease Resource**: The leader election uses a `Lease` resource from the `coordination.k8s.io/v1` API group
2. **Distributed Lock**: Multiple pods compete to acquire/hold the lease
3. **Only One Leader**: Only the pod holding the lease runs the business logic
4. **Automatic Failover**: If the leader crashes, another pod automatically takes over

## Implementation Details

The Go operator (main.go lines 118-194) configures leader election with:
- **LeaderElectionID**: `d864aab0.amq.io` - unique identifier for the lock
- **LeaseDuration**: 15 seconds - how long a leader holds the lock
- **RenewDeadline**: 10 seconds - how long leader has to renew before giving up
- **RetryPeriod**: 2 seconds - how often non-leaders retry

This Java implementation mirrors those exact settings.

## Required RBAC Permissions

The application needs permissions on:
- `coordination.k8s.io/leases` - for the leader election lock
- `configmaps` - legacy support (Leases are preferred)
- `events` - for recording leadership changes

See `leader-election-rbac.yaml` for the complete RBAC setup.

## Building

```bash
mvn clean package
```

This creates an uber-jar at `target/lock-demo-1.0-SNAPSHOT.jar`

## Running Locally (against a cluster)

```bash
# Make sure your kubectl is configured to talk to a cluster
export POD_NAME=local-test-$(hostname)
export OPERATOR_NAMESPACE=default

java -jar target/lock-demo-1.0-SNAPSHOT.jar
```

## Running in Kubernetes

1. Build and push Docker image (create your own Dockerfile)
2. Apply RBAC:
   ```bash
   kubectl apply -f leader-election-rbac.yaml
   ```
3. Update the deployment image in `leader-election-rbac.yaml`
4. Deploy with multiple replicas:
   ```bash
   kubectl apply -f leader-election-rbac.yaml
   ```

## Verifying Leader Election

Check which pod is the leader:

```bash
# View the lease resource
kubectl get lease d864aab0.amq.io -o yaml

# The holderIdentity field shows the current leader pod name
```

Watch the logs of multiple pods - only one will show "Started leading".

## Key Differences from REST APIs

- **No HTTP calls**: This uses the Kubernetes API to read/write Lease resources
- **Distributed consensus**: The Kubernetes API server provides the coordination
- **Built into kubernetes client**: The `client-java-extended` library handles all the complexity
- **Automatic renewal**: The leader automatically renews the lease in the background

## References

- Kubernetes Java Client: https://github.com/kubernetes-client/java
- Go controller-runtime leaderelection: https://pkg.go.dev/sigs.k8s.io/controller-runtime/pkg/leaderelection
- Lease API: https://kubernetes.io/docs/reference/kubernetes-api/cluster-resources/lease-v1/
