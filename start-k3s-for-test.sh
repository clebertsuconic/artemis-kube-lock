#!/bin/bash
# Start K3s in Docker for testing

set -e

CONTAINER_NAME="k3s-test"

# Check if already running
if docker ps -a --format '{{.Names}}' | grep -q "^${CONTAINER_NAME}$"; then
    echo "K3s container already exists. Stopping and removing..."
    docker rm -f ${CONTAINER_NAME}
fi

echo "Starting K3s container..."
docker run -d \
    --name ${CONTAINER_NAME} \
    --privileged \
    -p 6443:6443 \
    rancher/k3s:v1.27.4-k3s1 \
    server --tls-san=127.0.0.1

echo "Waiting for K3s to be ready..."
sleep 15

# Get kubeconfig
docker exec ${CONTAINER_NAME} cat /etc/rancher/k3s/k3s.yaml | \
    sed 's/127.0.0.1/localhost/g' > /tmp/k3s-kubeconfig.yaml

# Apply RBAC
echo "Applying RBAC..."
docker cp leader-election-rbac.yaml ${CONTAINER_NAME}:/tmp/rbac.yaml
docker exec ${CONTAINER_NAME} kubectl apply -f /tmp/rbac.yaml

echo "K3s is ready!"
echo "KUBECONFIG exported to: /tmp/k3s-kubeconfig.yaml"
echo ""
echo "To use it:"
echo "  export KUBECONFIG=/tmp/k3s-kubeconfig.yaml"
echo ""
echo "To stop:"
echo "  docker rm -f ${CONTAINER_NAME}"
