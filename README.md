<p align="center">
  <img src="frontend/public/images/nti-logo.png" height="100"/>
  &nbsp;&nbsp;&nbsp;&nbsp;
  <img src="frontend/public/images/ivolve-logo.png" height="100"/>
</p>

<h1 align="center">CloudDevOpsProject</h1>

<h3 align="center">NTI × iVolve Technologies – DevOps Final Project</h3>

A microservices web application (registration, login, DevOps roadmap page) taken through a complete DevOps workflow: containerization, infrastructure as code, configuration management, Kubernetes, CI with Jenkins, and GitOps delivery with ArgoCD.

> **Important – how this project was run.** No real AWS account was used. The AWS resources were provisioned against **Floci**, a local AWS emulator, and the Kubernetes workloads run on a local **kind** cluster on a RHEL VM. Everything that was and was not executed is listed in [Notes and limitations](#notes-and-limitations).

---

## Table of contents

1. [Architecture](#1-architecture)
2. [Repository structure](#2-repository-structure)
3. [Task 1 – GitHub repository](#task-1--github-repository)
4. [Task 2 – Docker and Docker Compose](#task-2--docker-and-docker-compose)
5. [Task 3 – Terraform (on Floci)](#task-3--terraform-on-floci)
6. [Task 4 – Ansible](#task-4--ansible)
7. [Task 5 – Kubernetes](#task-5--kubernetes)
8. [Task 6 – Jenkins pipelines and shared library](#task-6--jenkins-pipelines-and-shared-library)
9. [Task 7 – ArgoCD](#task-7--argocd)
10. [Notes and limitations](#notes-and-limitations)

---

## 1. Architecture

```text
                    ┌──────────────┐
                    │   Browser    │
                    └──────┬───────┘
                           │ HTTP
                    ┌──────▼───────┐
                    │   Frontend   │  Node.js / Express / EJS  (port 3000)
                    └──┬────────┬──┘
                       │        │
              ┌────────▼──┐  ┌──▼──────────┐
              │   Auth    │  │   Roadmap   │
              │  Python   │  │    Java     │
              │ (port 5000)│  │ (port 8080) │
              └─────┬─────┘  └─────────────┘
                    │
              ┌─────▼─────┐
              │   MySQL   │  (port 3306)
              └───────────┘
```

| Service | Technology | Port | Responsibility |
| --- | --- | --- | --- |
| Frontend | Node.js / Express / EJS | 3000 | Web UI, talks to the other services |
| Auth Service | Python (gunicorn) | 5000 | Registration and login, the only service that talks to MySQL |
| Roadmap Service | Java (Maven build, `java -jar app.jar`) | 8080 | Roadmap data, health at `/actuator/health` |
| MySQL | MySQL 8.4 | 3306 | Stores user accounts |

Configuration is passed through environment variables (`AUTH_SERVICE_URL`, `ROADMAP_SERVICE_URL` for the frontend; `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` for the auth service). No real secrets are committed.

---

## 2. Repository structure

```text
.
├── frontend/            # Node.js frontend + Dockerfile + Jenkinsfile
├── auth-service/        # Auth service + Dockerfile + Jenkinsfile
├── roadmap-service/     # Roadmap service + Dockerfile + Jenkinsfile
├── docker-compose.yml   # Local run with MySQL
├── terraform/           # Modules: network, server, eks, ecr (+ backend.tf)
├── ansible/             # Dynamic inventory + playbook + roles
├── k8s/                 # Kubernetes manifests (namespace, storage, config, workloads, ingress)
├── vars/                # Jenkins shared library (microservicePipeline.groovy)
├── argocd/              # ArgoCD Application
└── screenshots/         # Proof of execution, grouped by task
```

---

## Task 1 – GitHub repository

Repository: `sofiabahaa20/CloudDevOpsProject`.

- `main` holds the project source and the default manifests.
- `floci-test` is the branch used for the local demo: Jenkins pushes the updated image tags there and ArgoCD syncs from it, so `main` stays untouched by the pipelines.

---

## Task 2 – Docker and Docker Compose

Each service has its own `Dockerfile`. `docker-compose.yml` runs the four containers (frontend, auth, roadmap, MySQL) on one network with health checks, and `depends_on` conditions so that MySQL starts first, then the backend services, then the frontend. The frontend is published on host port `3001`.

```bash
docker compose up -d
docker compose ps
```

| | |
| --- | --- |
| ![compose up](screenshots/02-docker-compose/01-compose-up-healthy.png) | ![compose ps](screenshots/02-docker-compose/02-compose-ps.png) |
| ![login](screenshots/02-docker-compose/03-app-login-page.png) | ![roadmap](screenshots/02-docker-compose/04-app-after-login.png) |

All four containers become healthy, and registering and logging in works end to end (frontend → auth → MySQL, then the roadmap page).

---

## Task 3 – Terraform (on Floci)

The `terraform/` directory contains four modules: `network`, `server` (Jenkins EC2 instance), `eks` and `ecr`, plus `versions.tf`, `variables.tf`, `outputs.tf` and `backend.tf` (S3 backend with a DynamoDB lock table, with a placeholder bucket name for real AWS).

Because there was no AWS account, the code was applied to **Floci** using a git-ignored override file (`floci_override.tf`, example committed as `floci_override.tf.example`) that points the provider to Floci and uses local state.

**Result:** 40 resources added: a VPC with public and private subnets, internet gateway, NAT gateway, route tables, network ACLs, the Jenkins security group and EC2 instance, an EKS cluster with 2 node groups, and 3 ECR repositories (`clouddevops-auth`, `clouddevops-roadmap`, `clouddevops-frontend`).

![terraform apply](screenshots/03-terraform/01-terraform-apply-and-outputs.png)

| | |
| --- | --- |
| ![ec2](screenshots/03-terraform/02-ec2-instances-jenkins-and-eks-node.png) | ![eks](screenshots/03-terraform/03-eks-cluster.png) |
| ![ecr](screenshots/03-terraform/04-ecr-repositories.png) | ![vpc](screenshots/03-terraform/05-vpc-security-groups-keypair.png) |

### Running the Terraform on Floci

```bash
export AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test AWS_DEFAULT_REGION=us-east-1
aws ec2 create-key-pair --key-name clouddevops-key --endpoint-url http://localhost:4566 \
  --query KeyMaterial --output text > clouddevops-key.pem

cd terraform
cp floci_override.tf.example floci_override.tf   # points the provider to Floci + local state
terraform init -reconfigure
terraform apply
```

- `floci_override.tf` is git-ignored. Do not use it when deploying to real AWS.
- For real AWS, set a real S3 bucket name in `backend.tf` and keep the DynamoDB lock table.
- `jenkins_public_ip` is an address inside Floci's emulated VPC, not a reachable machine.

---

## Task 4 – Ansible

`ansible/` contains:

- `ansible.cfg` and a **dynamic inventory** (`inventory/aws_ec2.yml`, `amazon.aws.aws_ec2` plugin) that selects running instances tagged `Role: jenkins` and groups them as `role_jenkins`.
- `playbook.yml` which configures the Jenkins server using four roles: `java`, `jenkins`, `docker`, `trivy`.

Tasks listed by `ansible-playbook playbook.yml --list-tasks`: install OpenJDK 17; install Jenkins (prerequisites, apt key, apt repository, install, enable and start); install Docker (enable and start, allow the `jenkins` user to use Docker); install Trivy (prerequisites, apt key, apt repository, install).

![ansible tasks](screenshots/04-ansible/01-playbook-list-tasks.png)

**Status: validated only** (syntax check and task listing). The Jenkins "server" exists only inside Floci's emulation and cannot be reached over SSH, so the playbook was not executed against a live host. The warning `Could not match host pattern` in the screenshot comes from that: no running instance matched while Floci was stopped. The `apt_repository` deprecation warnings come from the installed ansible-core version.

---

## Task 5 – Kubernetes

Manifests in `k8s/` create, in the `ivolve` namespace:

- Namespace `ivolve`
- StorageClass `ivolve-sc`
- ConfigMap `ivolve-config` and Secret `ivolve-secret`
- **StatefulSet `mysql`** with a headless service (`ClusterIP: None`) and a `volumeClaimTemplate`
- Deployments and ClusterIP services for `auth`, `roadmap` and `frontend`
- Ingress `frontend-ingress` (nginx) in front of the frontend

Deployed on a local **kind** cluster (`clouddevops`) with **ingress-nginx** installed.

| | |
| --- | --- |
| ![pods](screenshots/05-kubernetes/01-namespace-pods-services.png) | ![storage](screenshots/05-kubernetes/02-storageclass-and-pvc.png) |
| ![sts](screenshots/05-kubernetes/03-statefulset-and-deployments.png) | ![sts describe](screenshots/05-kubernetes/04-statefulset-describe-headless-service.png) |
| ![cm](screenshots/05-kubernetes/05-configmap-and-secret.png) | ![ingress](screenshots/05-kubernetes/06-ingress-and-curl-200.png) |

---

## Task 6 – Jenkins pipelines and shared library

The pipeline logic lives in a **Jenkins shared library** (`vars/microservicePipeline.groovy`, library name `clouddevops-shared-lib`). Each service has a short `Jenkinsfile` that calls it, so the three pipelines share one definition.

Stages: **Checkout SCM → Build Image → Scan Image (Trivy) → Push Image (ECR) → Delete Image Locally → Update Manifests → Push Manifests**.

- Images are tagged with the build number and pushed to the ECR repositories (served by Floci).
- *Update Manifests* edits the image tag in the service's file under `k8s/`; *Push Manifests* commits it and pushes to the branch `floci-test`, which ArgoCD watches.
- Three jobs, each "Pipeline script from SCM" on `main`: `auth-service-pipeline`, `roadmap-service-pipeline`, `frontend-pipeline`.
- Registry endpoint and push branch are overridable through Jenkins global environment variables (`AWS_ENDPOINT_URL`, `ECR_REGISTRY`, `GIT_PUSH_BRANCH`), which is how the same code runs against Floci or real AWS.

| | |
| --- | --- |
| ![auth](screenshots/06-jenkins/01-auth-service-pipeline.png) | ![roadmap](screenshots/06-jenkins/02-roadmap-service-pipeline.png) |
| ![frontend](screenshots/06-jenkins/03-frontend-pipeline.png) | ![ecr](screenshots/06-jenkins/04-ecr-images-after-pipelines.png) |

---

## Task 7 – ArgoCD

`argocd/application.yaml` defines the `clouddevops` Application: repository `CloudDevOpsProject`, target revision `floci-test`, path `k8s`, destination namespace `ivolve`, **automated sync** with `CreateNamespace`.

The history shows the GitOps loop working: Jenkins pushed a manifest commit (`Update frontend image to 1`) and ArgoCD synced it automatically; a later manual commit to the same branch was also synced automatically.

| | |
| --- | --- |
| ![apps](screenshots/07-argocd/01-applications-healthy-synced.png) | ![summary](screenshots/07-argocd/02-app-summary.png) |
| ![tree 1](screenshots/07-argocd/03-resource-tree-part1.png) | ![tree 2](screenshots/07-argocd/04-resource-tree-part2.png) |
| ![history](screenshots/07-argocd/05-history-jenkins-commit-auto-sync.png) | ![cli](screenshots/07-argocd/06-kubectl-application-status.png) |

Final state: **Healthy** and **Synced** (13 resources).

---

## Notes and limitations

These are listed explicitly so the results are not misread:

1. **Floci instead of AWS.** Terraform was applied to the Floci emulator, not to a real account. Floci loses its ECR repositories after a VM restart, so they must be recreated (`aws ecr create-repository ...`) before running the pipelines again.
2. **Images inside kind.** The kind node cannot reach Floci's `localhost:4566` registry. The images running in the cluster (`auth:2`, `frontend:1`, `roadmap:4`) were loaded into kind manually from the earlier Docker Compose builds, so they were **not** pulled from the pipeline-pushed images. The pipelines themselves ran successfully (screenshots in Task 6) and updated the manifests that ArgoCD synced. `mysql:8.4` was loaded the same way.
3. **StorageClass on `floci-test` only.** `ivolve-sc` uses `rancher.io/local-path` on the `floci-test` branch because the kind cluster has no EBS CSI driver. The default manifests on `main` keep the AWS EBS provisioner for a real cluster.
4. **Ansible not executed against a live host** (see Task 4).
5. **Kubernetes ingress** needed ingress-nginx to be installed on kind for the Ingress to get an address.
6. For a real AWS deployment: set a real S3 backend bucket, remove `floci_override.tf`, use the real ECR registry URL in `ECR_REGISTRY`, and point ArgoCD at `main`.
