# REBOOT

## 1. Project Overview

REBOOT is a digital platform designed to promote the repair, reuse, donation, and recycling of electronic devices.

This repository centralizes the development of the platform's applications, microservices, automation workflows, and infrastructure configuration.

The project follows a microservices architecture, allowing each service and application to be developed, tested, and deployed independently.

## 2. Repository Structure

```text
reboot/
├── services/
│   ├── identity-service/
│   └── organization-service/
│
├── clients/
│   ├── web/
│   ├── desktop/
│   └── mobile/
│
├── infrastructure/
│   ├── docker/
│   │   └── nginx/
│   └── terraform/
│
├── automation/
│   └── n8n/
│
├── shared/
├── scripts/
├── .github/
│   └── workflows/
│
├── .gitignore
└── README.md
```

## 3. Main Components

### Microservices

- **Identity Service:** User authentication, sessions, roles, and permissions.
- **Organization Service:** Organization management and membership administration.

### Client Applications

- **Web:** Web application.
- **Desktop:** Desktop application using Electron.
- **Mobile:** Mobile application using Capacitor.

### Infrastructure

- **Docker:** Local development environment and container configuration.
- **Terraform:** Infrastructure as Code for AWS resources.

### Automation

- **n8n:** Workflow automation and external service integrations.

### Supporting Directories

- **shared:** Components and resources shared between applications when necessary.
- **docs:** Technical documentation and architectural decisions.
- **scripts:** Development and maintenance scripts.
- **.github/workflows:** GitHub Actions automation workflows.

## 4. Technology Stack

| Component | Technology |
|---|---|
| Backend | Java 21 + Spring Boot |
| Identity Database | PostgreSQL |
| Organization Database | PostgreSQL |
| Desktop | Electron |
| Mobile | Capacitor |
| Containers | Docker |
| Infrastructure | Terraform |
| Automation | n8n |
| Version Control | Git + GitHub |

## 5. Architectural Principles

REBOOT follows these architectural principles:

- Microservices architecture.
- Database per Microservice.
- Independent development and deployment.
- Separation of concerns.
- Infrastructure as Code.
- Containerized local development.

Each microservice owns and manages its own data. Services communicate through defined APIs and messaging mechanisms rather than accessing each other's databases directly.

## 6. Development Setup

### Prerequisites

Install the following tools according to the component being developed:

- Git
- Visual Studio Code
- Java 21 (for backend development)
- Docker Desktop
- Node.js and npm (for client development)
- Terraform CLI (for infrastructure development)

### Clone the Repository

```bash
git clone https://github.com/reboot-ec/reboot
cd reboot
```

Replace `USERNAME` with the GitHub account or organization that owns the repository.

## 7. Development Guidelines

- Keep each microservice independent.
- Maintain separate databases for each microservice.
- Do not commit credentials, passwords, tokens, or environment files.
- Document important architectural decisions.
- Use Terraform for AWS infrastructure provisioning.
- Follow consistent naming and folder organization.
- Keep client applications independent while consuming shared backend APIs.

### Repository security

- Keep `frontend/package-lock.json`, Maven and Gradle wrappers, every `.terraform.lock.hcl`, sanitized examples, monitoring configuration and dashboard definitions in Git.
- Use local `.env` files or the approved secret store. Never commit live credentials, token exports, private keys, signing settings, keystores or populated Terraform variable files. Review examples before staging.
- Treat saved Terraform plans and state (including backups, JSON exports and encrypted review bundles) as sensitive. Use the configured state backend and restricted temporary storage for plans. Discard local review copies after use. Never paste plan or state contents into logs or tickets.
- Keep builds, caches, test reports, browser sessions, screenshots, traces and monitoring data out of Git. Review staged paths with `git diff --cached --name-status`. Ignore rules do not affect tracked files. Use `git rm --cached -- 'path'` to retain a local copy while staging removal. Earlier commits remain accessible.
- For suspected exposure, restrict access, privately notify the owner with paths and commit IDs, and assess affected environments and copies. Revoke or rotate confirmed exposed credentials immediately, update consumers and verify recovery. If disclosure cannot be ruled out, treat affected credentials as compromised. Coordinate any history cleanup separately with owner approval.


## 8    . Local Development Environment

REBOOT uses Docker Compose to run its local development dependencies.

The local environment includes two independent PostgreSQL databases:

- Identity Service Database
- Organization Service Database

Each database has its own credentials, Docker network, and persistent volume.

### Prerequisites

- Docker Desktop
- Docker Compose V2
- Git

### Environment Configuration

Clone the repository:

```bash
git clone https://github.com/reboot-ec/reboot
cd reboot
```

Create the local environment file:

```powershell
Copy-Item .env.example .env
```

Update `.env` with secure local passwords.

Do not commit the `.env` file.

### Start the Local Environment

From the repository root, execute:

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml up -d
```

### Check Container Status

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml ps
```

Both PostgreSQL containers should become healthy.

### View Logs

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml logs -f
```

### Stop the Local Environment

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml down
```

Stopping the environment does not delete persistent database volumes.

### Restart the Local Environment

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml up -d
```

Existing database data will be preserved.

### Database Connectivity

Identity Service connects to its database using:

- Host: identity-db
- Port: 5432
- Database: identity_db
- Network: reboot-identity-network

Organization Service connects to its database using:

- Host: organization-db
- Port: 5432
- Database: organization_db
- Network: reboot-organization-network

Database credentials must be obtained from the corresponding environment variables.

Each microservice must connect only to its own database.

## End-to-end tests

Run `python tests/e2e/run.py` against the running Identity and Organization services. The [E2E guide](tests/e2e/README.md) includes the Compose startup command and URL settings.
