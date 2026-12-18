# Build and check backend images

Run commands from this repository root unless a step names another repository.

## Docker

The backend needs PostgreSQL and a 32-byte Base64 `DATA_ENCRYPTION_KEY` to start. It also needs the
AI service for prediction requests. Docker image builds skip tests; run the backend tests separately
as described below.

| File               | Use                                              | Runtime |
| ------------------ | ------------------------------------------------ | ------- |
| `Dockerfile.local` | Run Maven and the backend for local development. | JDK 25  |
| `Dockerfile.dev`   | Build a layered JAR and run a dev image.         | JDK 25  |
| `Dockerfile.prod`  | Build the same layered JAR for production.       | JRE 25  |

All three listen on port `8080` in the container. The local image starts Maven; the dev and
production images start the packaged JAR as a non-root user.

## Run all application containers

Use the
[Docker setup](https://github.com/Disease-Prediction-ASET26/disease-prediction-docker/tree/main/docs).
It owns the shared Compose profiles and their commands.

### Build and run a backend image

From this repository, build the image you want to check:

```bash
docker build -f Dockerfile.local -t disease-prediction-be:local .
docker build -f Dockerfile.dev -t disease-prediction-be:dev .
docker build -f Dockerfile.prod -t disease-prediction-be:prod .
```

To run the dev image with this repository's local PostgreSQL, first configure `.env` and start the
database as described in [Local database](local-development.md#local-database-postgresql-in-docker).
Then run:

```bash
docker run --rm --name backend-check \
  --network disease-prediction-be_default \
  --env-file .env \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/disease_prediction \
  -p 127.0.0.1:18080:8080 disease-prediction-be:dev
```

This example uses the default database name and Compose project name. Adjust the URL and network if
you changed them. Stop the container with Ctrl+C. The database stays running until
`docker compose down`. Replace `:dev` with `:prod` to check the production image. For predictions,
connect an AI service and set `PREDICTION_SERVICE_BASE_URL` to its address on the same network, or
use the full stack above.

## CI image platforms

CI publishes Linux ARM64 images for the Oracle deployment. To enable AMD64 again, follow the
[CI image platform guide](https://github.com/Disease-Prediction-ASET26/disease-prediction-ci/blob/main/docs/images.md).

## Release versions

CI calculates image versions from Conventional Commits. The Maven version is the initial seed. See
the
[CI image guide](https://github.com/Disease-Prediction-ASET26/disease-prediction-ci/tree/main/docs).
Run the host tests separately; image builds skip them.
