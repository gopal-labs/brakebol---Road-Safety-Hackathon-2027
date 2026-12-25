# BrakeBol API image. Build from the repository root:  docker build -f backend/Dockerfile -t brakebol-api .
FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /srv
COPY backend/requirements.txt backend/requirements.txt
RUN pip install --no-cache-dir -r backend/requirements.txt
COPY backend backend
COPY data/demo data/demo
RUN useradd -r -u 10001 brakebol && mkdir -p /srv/state && chown brakebol /srv/state
USER brakebol
ENV DATABASE_URL=sqlite:////srv/state/brakebol.db
EXPOSE 8000
HEALTHCHECK --interval=30s --timeout=5s CMD python -c "import urllib.request;urllib.request.urlopen('http://127.0.0.1:8000/health')"
CMD ["uvicorn", "--factory", "backend.main:app_factory", "--host", "0.0.0.0", "--port", "8000"]
