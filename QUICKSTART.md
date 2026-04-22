# Quick Start Guide

## Prerequisites
- minikube running
- kubectl configured to talk to minikube
- Java 11+ and Maven installed

## Option 1: Run Locally (Easiest for Testing)

This runs the Java application on your laptop, but it talks to the minikube cluster via REST API.

### Step 1: Start minikube
```bash
minikube start
```

### Step 2: Create RBAC permissions
```bash
kubectl apply -f leader-election-rbac.yaml
```

### Step 3: Build the application
```bash
mvn clean package
```

### Step 4: Run it locally
```bash
# Set required environment variables
export POD_NAME=local-test-$(hostname)
export OPERATOR_NAMESPACE=default

# Run the application
java -jar target/lock-demo-1.0-SNAPSHOT.jar
```

You should see output like:
```
Starting leader election for identity: local-test-yourhost
I am the new leader: local-test-yourhost
Started leading - this instance is now the leader
Running as leader - starting reconciliation loops
Leader is running...
```

### Step 5: Test with multiple instances

Open another terminal and run:
```bash
export POD_NAME=local-test-2
export OPERATOR_NAMESPACE=default
java -jar target/lock-demo-1.0-SNAPSHOT.jar
```

This second instance will NOT become the leader - you'll see:
```
Starting leader election for identity: local-test-2
New leader elected: local-test-yourhost
```

### Step 6: Verify the Lease

```bash
# Check the lease resource
kubectl get lease d864aab0.amq.io -o yaml

# You'll see output showing who holds the lease
```

### Step 7: Test Failover

Kill the first instance (Ctrl+C) and watch the second instance take over leadership!

---

## Option 2: Run in Kubernetes (More Realistic)

### Step 1: Build Docker image in minikube
```bash
# Use minikube's Docker daemon
eval $(minikube docker-env)

# Create a Dockerfile (see below)
docker build -t lock-demo:latest .
```

### Step 2: Update the deployment YAML

Edit `leader-election-rbac.yaml` and change the image line:
```yaml
image: lock-demo:latest
imagePullPolicy: Never  # Important for minikube local images
```

### Step 3: Deploy to Kubernetes
```bash
kubectl apply -f leader-election-rbac.yaml
```

### Step 4: Watch the pods
```bash
# See which pods are running
kubectl get pods -l app=leader-election-app

# Watch logs from all pods
kubectl logs -f -l app=leader-election-app --all-containers=true
```

Only ONE pod will show "Started leading" - the others will wait.

### Step 5: Test failover
```bash
# Delete the leader pod
kubectl delete pod <leader-pod-name>

# Watch another pod take over leadership
kubectl logs -f -l app=leader-election-app --all-containers=true
```

---

## Dockerfile (for Option 2)

Create this file as `Dockerfile` in the lock-demo directory:

```dockerfile
FROM eclipse-temurin:11-jre

WORKDIR /app
COPY target/lock-demo-1.0-SNAPSHOT.jar /app/app.jar

CMD ["java", "-jar", "app.jar"]
```
