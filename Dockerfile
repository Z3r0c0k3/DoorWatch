# syntax=docker/dockerfile:1
FROM ghcr.io/astral-sh/uv:0.13.9@sha256:d3b601f0c7b118bc1753febf7c41cc80981df678445e0254284eecf84db79a7d AS uv
FROM python:3.12-slim-trixie@sha256:df5f432ededef71dda688441d1e57f631b2427541ac6cce5cf65da41745d3f76 AS python

FROM python AS dependencies
WORKDIR /app
COPY --from=uv /uv /usr/local/bin/uv
COPY pyproject.toml uv.lock ./
RUN uv sync --frozen --no-dev --extra vision --no-install-project \
    --python /usr/local/bin/python --no-python-downloads --no-cache

FROM python AS server
LABEL org.opencontainers.image.source="https://github.com/Z3r0c0k3/DoorWatch"
ENV PATH="/app/.venv/bin:${PATH}" \
    PYTHONPATH=/app \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    OPENCV_OPENCL_RUNTIME=disabled \
    OPENCV_FOR_THREADS_NUM=2 \
    OPENBLAS_NUM_THREADS=1 \
    OMP_NUM_THREADS=1 \
    DOORWATCH_CONTAINER=1 \
    DOORWATCH_FRONT_BIND=0.0.0.0

RUN apt-get update \
    && apt-get install -y --no-install-recommends libstdc++6 \
    && rm -rf /var/lib/apt/lists/* \
    && install -d -m 0700 -o 10001 -g 10001 /data
COPY --from=dependencies /app/.venv /app/.venv
COPY models/person.onnx models/LICENSE-NanoDet.txt /app/models/
COPY doorwatch/ /app/doorwatch/

WORKDIR /data
USER 10001:10001
# Check native video support and the bundled model without a camera or network.
RUN python -c "import cv2; from doorwatch.config import MODEL; from doorwatch.vision import _verify; _verify(MODEL.read_bytes()); assert cv2.videoio_registry.hasBackend(cv2.CAP_FFMPEG); assert not cv2.dnn.readNetFromONNX(str(MODEL)).empty()"
EXPOSE 8765/tcp 8767/tcp
HEALTHCHECK --interval=20s --timeout=6s --start-period=25s --retries=3 \
    CMD ["python", "-m", "doorwatch", "healthcheck"]
ENTRYPOINT ["python", "-m", "doorwatch"]
CMD ["serve"]
