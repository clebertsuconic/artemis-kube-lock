# Kubernetes Leader Election Testing with K3s in Docker

This project includes integration tests for Kubernetes leader election that run using K3s in Docker.

## Quick Start

### Option 1: Using the provided script (Recommended)

```bash
# Start K3s with RBAC configured
./start-k3s-for-test.sh

# Run the tests
KUBECONFIG=/tmp/k3s-kubeconfig.yaml mvn test

# Clean up when done
docker rm -f k3s-test
```

### Option 2: Manual Docker Commands

```bash
# Start K3s
docker run -d \
    --name k3s-test \
    --privileged \
    -p 6443:6443 \
    rancher/k3s:v1.27.4-k3s1 \
    server --tls-san=127.0.0.1

# Wait for it to be ready
sleep 15

# Get kubeconfig
docker exec k3s-test cat /etc/rancher/k3s/k3s.yaml | \
    sed 's/127.0.0.1/localhost/g' > /tmp/k3s-kubeconfig.yaml

# Apply RBAC
docker cp leader-election-rbac.yaml k3s-test:/tmp/rbac.yaml
docker exec k3s-test kubectl apply -f /tmp/rbac.yaml

# Run tests
KUBECONFIG=/tmp/k3s-kubeconfig.yaml mvn test

# Clean up
docker rm -f k3s-test
```

## CI/CD Integration

### GitHub Actions Example

```yaml
name: Test
on: [push, pull_request]

jobs:
  test:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v3
      
      - name: Set up JDK 11
        uses: actions/setup-java@v3
        with:
          java-version: '11'
          distribution: 'temurin'
      
      - name: Start K3s
        run: ./start-k3s-for-test.sh
      
      - name: Run tests
        env:
          KUBECONFIG: /tmp/k3s-kubeconfig.yaml
        run: mvn test
      
      - name: Cleanup
        if: always()
        run: docker rm -f k3s-test
```

### GitLab CI Example

```yaml
test:
  image: maven:3.9-eclipse-temurin-11
  services:
    - docker:dind
  variables:
    DOCKER_HOST: tcp://docker:2375
    DOCKER_TLS_CERTDIR: ""
  script:
    - ./start-k3s-for-test.sh
    - export KUBECONFIG=/tmp/k3s-kubeconfig.yaml
    - mvn test
  after_script:
    - docker rm -f k3s-test || true
```

### Jenkins Pipeline Example

```groovy
pipeline {
    agent any
    
    stages {
        stage('Test') {
            steps {
                sh './start-k3s-for-test.sh'
                sh 'KUBECONFIG=/tmp/k3s-kubeconfig.yaml mvn test'
            }
        }
    }
    
    post {
        always {
            sh 'docker rm -f k3s-test || true'
        }
    }
}
```

## How it Works

1. **K3s in Docker**: Runs a full Kubernetes cluster inside a single Docker container
2. **RBAC Setup**: Automatically applies the required ServiceAccount, Role, and RoleBinding
3. **Leader Election**: Tests create and compete for a Lease resource in Kubernetes
4. **Validation**: Tests verify that:
   - Leadership is acquired
   - Lease resource exists with correct holder
   - Only one instance becomes leader when multiple compete

## Test Classes

- **LeaderElectionManualTest**: Integration tests that use an existing K3s cluster
  - `testLeaderElectionAcquiresLease`: Single instance becomes leader
  - `testMultipleInstancesOnlyOneLeader`: Multiple instances compete, only one wins

- **LeaderElectionTest**: Testcontainers-based tests (may have Docker API version issues)

## Requirements

- Docker (only requirement!)
- Maven 3.x
- JDK 11+
- No Kubernetes installation needed on host

## Troubleshooting

### K3s not starting
```bash
# Check if port 6443 is already in use
netstat -tuln | grep 6443

# Check K3s logs
docker logs k3s-test
```

### RBAC permission errors
```bash
# Verify RBAC was applied
docker exec k3s-test kubectl get sa,role,rolebinding

# Re-apply if needed
docker cp leader-election-rbac.yaml k3s-test:/tmp/rbac.yaml
docker exec k3s-test kubectl apply -f /tmp/rbac.yaml
```

### Tests can't connect to K3s
```bash
# Verify kubeconfig is correct
KUBECONFIG=/tmp/k3s-kubeconfig.yaml kubectl get nodes

# Should show one node in Ready state
```

## Why K3s in Docker?

- **No Installation Required**: Only needs Docker (already in most CI environments)
- **Fast**: Starts in ~15 seconds
- **Isolated**: Each test run gets a clean cluster
- **Lightweight**: ~200MB image, minimal resource usage
- **Real Kubernetes**: Full API compatibility, not a mock
- **CI-Friendly**: Works in GitHub Actions, GitLab CI, Jenkins, etc.
