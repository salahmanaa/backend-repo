# backend-repo

Service backend Java Maven connecté à PostgreSQL pour le **TP : Déploiement et préparation des artifacts avec plusieurs dépôts GitHub** (EMSI Tanger — 5DDSIT).

## Endpoints REST

- `GET /api/health` : état du service et de la base PostgreSQL
- `GET /api/info` : version, hostname du conteneur, version Java, statistiques des tâches
- `GET /api/tasks` : liste des tâches persistées dans PostgreSQL
- `POST /api/tasks` : ajout d'une tâche (`{"title":"..."}`)
- `POST /api/tasks/{id}/toggle` : bascule l'état `done`
- `DELETE /api/tasks/{id}` : supprime une tâche

## Structure

```text
backend-repo/
├── .github/workflows/ci.yml
├── maven/
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/emsi/backend/App.java
│       └── test/java/com/emsi/backend/AppTest.java
├── Dockerfile
└── Jenkinsfile
```

## Build Docker

```bash
docker build -t salahmanaa/backend:latest .
```

## Configuration CI/CD

- **Jenkins** : créer un credential `Username with password` nommé `dockerhub-creds`.
- **GitHub Actions** : ajouter les secrets `DOCKERHUB_USERNAME` et `DOCKERHUB_TOKEN` (et optionnellement `DEPLOY_REPO_TOKEN` pour déclencher automatiquement `infra-deploy-repo`).
