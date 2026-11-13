# NLP 라이선스 목록

- 대상: 서비스(`app/`)가 직접 불러 쓰는 패키지와 모델. 서버 실행에 쓰는 `uvicorn`, PDF 업로드를 받는 `python-multipart`, `kiwipiepy`가 읽는 형태소 모델 `kiwipiepy_model`을 포함한다
- 빼는 것: 개발·평가용(`pytest`, `httpx`, `psutil`, `scikit-learn` 직접 사용), 위 패키지가 내부에서 끌어오는 하위 의존성. 하위 의존성 버전은 `requirements.lock`에 있다
- 버전은 `requirements.lock` 기준. 라이선스는 패키지 메타데이터(`pip-licenses`, 2026-11-12)와 Hugging Face API에서 확인했다

## 모델

| 모델 | 라이선스 | 용도 |
|---|---|---|
| dragonkue/multilingual-e5-small-ko-v2 | Apache-2.0 (기반 intfloat/multilingual-e5-small은 MIT) | 근거 검색 임베딩 |
| cross-encoder/mmarco-mMiniLMv2-L12-H384-v1 | Apache-2.0 | 근거 판정 |

## 패키지

| 패키지 | 버전 | 라이선스 | 용도 |
|---|---|---|---|
| fastapi | 0.162.0 | MIT | API |
| pydantic | 2.14.3 | MIT | 요청·응답 검증 |
| starlette | 1.10.0 | BSD-3-Clause | API (fastapi 기반) |
| uvicorn | 0.54.0 | BSD-3-Clause | 서버 실행 |
| python-multipart | 0.0.32 | Apache-2.0 | PDF 업로드 |
| sentence-transformers | 6.2.0 | Apache-2.0 | 모델 불러오기·실행 |
| torch | 2.15.0 (CPU) | BSD-3-Clause 외 (메타데이터: Apache-2.0, BSD-2-Clause, BSL-1.0, ISC, MIT, Zlib 포함) | 모델 실행 |
| numpy | 2.5.4 | BSD-3-Clause 외 (메타데이터: 0BSD, MIT, Zlib, CC0-1.0 포함) | 벡터 계산 |
| kiwipiepy | 0.24.1 | Apache-2.0 | 한국어 형태소 분석 |
| kiwipiepy_model | 0.24.0 | Apache-2.0 | kiwipiepy 형태소 모델 |
| pypdf | 6.21.4 | BSD-3-Clause | PDF 글자 추출 |
| PyYAML | 6.0.3 | MIT | 지식 파일 읽기 |
