FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PIP_NO_CACHE_DIR=1

WORKDIR /app

COPY requirements.txt ./
RUN pip install --upgrade pip && pip install -r requirements.txt

COPY purveyor_auth ./purveyor_auth
COPY migrations ./migrations
COPY frappe ./frappe

RUN mkdir -p /app/data /app/storage/photos /app/storage/datasheets

EXPOSE 8000

CMD ["uvicorn", "purveyor_auth.app:app", "--host", "0.0.0.0", "--port", "8000"]
