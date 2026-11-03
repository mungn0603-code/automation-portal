FROM python:3.12-slim

WORKDIR /srv
COPY requirements.txt .
# GPU용 torch가 설치되지 않도록 CPU 인덱스에서 먼저 받는다
RUN pip install --no-cache-dir torch==2.15.0 --index-url https://download.pytorch.org/whl/cpu \
 && pip install --no-cache-dir -r requirements.txt
COPY app ./app
COPY config ./config

# 모델은 이미지에 넣지 않고 /models 볼륨에 내려받는다
ENV HF_HOME=/models \
    NLP_KB_DIR=/kb \
    NLP_DATA_DIR=/data

EXPOSE 8000
CMD ["uvicorn", "app.main:create_app", "--factory", "--host", "0.0.0.0", "--port", "8000"]
