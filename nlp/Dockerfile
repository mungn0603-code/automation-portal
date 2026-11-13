FROM python:3.12-slim

WORKDIR /srv
COPY requirements.lock .
# GPU용 torch가 설치되지 않도록 CPU 인덱스에서 먼저 받는다
RUN pip install --no-cache-dir torch==2.15.0 --index-url https://download.pytorch.org/whl/cpu \
 && pip install --no-cache-dir -r requirements.lock
COPY app ./app

# 모델은 이미지에 넣지 않는다. /models에 미리 받아 둔 캐시만 쓰고 실행 중에는 내려받지 않는다 (R-18, README)
ENV HF_HOME=/models \
    HF_HUB_OFFLINE=1 \
    NLP_KB_DIR=/kb \
    NLP_DATA_DIR=/data

EXPOSE 8000
# uvicorn은 모델을 다 읽은 뒤에야 포트를 연다. /health가 200이면 질문을 받을 수 있다 (R-19)
HEALTHCHECK --interval=10s --timeout=5s --start-period=120s --retries=3 \
  CMD ["python", "-c", "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=4)"]
CMD ["uvicorn", "app.main:create_app", "--factory", "--host", "0.0.0.0", "--port", "8000"]
