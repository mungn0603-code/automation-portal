# 추가 확인이 필요한 라이선스 및 위험 항목

이 표의 우선순위는 확인 작업의 우선순위이며, 확정적인 라이선스 위반 판정이 아니다.

| 우선순위 | 항목·확인 사실 | 조건별 영향·필요 조치 | 담당 |
| --- | --- | --- | --- |
| 높음 | Backend 전체 전이 그래프 미확인 | 현재 15개 직접 선언·41개 POM 관계만 확보. 실제 runtime/test/plugin 해석 목록과 bootJar의 BOOT-INF/lib를 대조하고 각 아티팩트 LICENSE/NOTICE 수집 | 백엔드·인프라 |
| 높음 | 최종 Docker 이미지의 OS/native 구성 미확인 | 고객·외부 팀에 이미지 복사본을 제공하는 경우 포함된 GPL/LGPL 등 조건을 구성요소별 검토. 운영 중인 사내 서버 접근과 이미지 재배포를 구분 | 인프라·배포 책임자 |
| 높음 | 모델은 Apache-2.0 선언, 학습 데이터 권리는 별개 | 상업 운영·가중치 재배포·추가 학습·데이터 재배포를 구분. 학습 데이터 조건이 가중치에 어떻게 영향을 주는지 자동 판단하지 말고 권리 검토 담당자 확인 | NLP·프로젝트 책임자 |
| 중간 | Lightning CSS MPL-2.0, Web dev 24항목 | 두 버전과 여러 플랫폼 변형. 미사용 optional도 lock 목록에 포함. 도구만 쓰고 코드를 배포하지 않는 경우와 바이너리/JS를 전달하는 경우를 구분 | 프론트·인프라 |
| 중간 | tqdm 4.70.1은 MPL-2.0 AND MIT | 설치 패키지의 파일별 예외·고지 확인. 서버에서 실행하는 경우와 Python 이미지/패키지를 전달하는 경우 구분 | NLP |
| 중간 | PyTorch·NumPy·SciPy 및 SymPy의 추가 고지 | PyPI 최상위 라이선스만으로 native/벤더 코드 전체 조건이 확정되지 않음. 선택한 CPU/ARM64 wheel별 고지 수집 | NLP·인프라 |
| 중간 | Temurin GPLv2 + Classpath exception | 애플리케이션이 자동으로 GPL이 된다고 단정하지 않음. 배포 JRE의 라이선스·추가 고지·소스 제공 방식은 별도 확인 | 인프라 |
| 중간 | JUnit launcher·JaCoCo EPL-2.0 | 테스트/도구 범위. 최종 런타임에 포함되는지 및 개발 이미지 재배포 여부 확인 | 백엔드·인프라 |
| 낮음 | caniuse-lite CC-BY-4.0, minimatch BlueOak-1.0.0 | 개발 그래프 항목. 데이터/코드 배포 여부에 맞는 고지·표시 조건 확인 | 프론트 |

## 모델·가중치·데이터셋·코드 구분

| 대상 | 확인한 근거 | 판단 범위·남은 일 |
| --- | --- | --- |
| 임베딩 가중치 | [고정 모델 카드](https://huggingface.co/dragonkue/multilingual-e5-small-ko-v2/blob/fcfc26bf355882620c48df58be112275bd756f50/README.md), API는 Apache-2.0 선언 | 요청 revision 일치. 별도 LICENSE 파일은 없음. 모델 재배포 시 고지 동봉 필요 |
| 재정렬 가중치 | [고정 모델 카드](https://huggingface.co/cross-encoder/mmarco-mMiniLMv2-L12-H384-v1/blob/1427fd652930e4ba29e8149678df786c240d8825/README.md), API는 Apache-2.0 선언 | 복제 업로더의 모델이 아니라 원래 지정한 저장소·revision을 확인 |
| 임베딩 기반 모델 | [intfloat/multilingual-e5-small](https://huggingface.co/intfloat/multilingual-e5-small), MIT 선언 | 고정 모델 카드의 기반 모델 설명과 대조. 기반 모델·코드 고지를 보존할 범위 확인 |
| 임베딩 학습 데이터 | 카드가 다른 Korean fine-tuning 데이터 구성 설명을 참조 | 개별 데이터셋과 원문 권리 전체는 미확인. 평가용 데이터와 학습용 데이터를 혼동하지 않음 |
| mMARCO | [공식 저장소 LICENSE](https://github.com/unicamp-dl/mMARCO/blob/main/LICENSE)는 Apache-2.0, [MS MARCO 원문 데이터 약관](https://microsoft.github.io/msmarco/Notice.html)은 비상업 연구 목적 명시 | 번역 데이터 저장소 코드·자료의 LICENSE가 원문 권리까지 해결한다고 단정하지 않음. 가중치의 상업 사용이 금지된다고도 자동 단정하지 않음. NLP 담당자와 권리 검토 필요 |
| 실행 코드·라이브러리 | 프로젝트 NLP 코드와 Python 패키지 목록 | 모델 카드의 Apache 선언이 모든 Python/native 패키지에 적용되는 것이 아님 |
| 프로젝트 지식 CSV·PDF | 저장소의 더미팩과 운영자가 제공할 문서 | 본 목록은 데이터 재배포 허가를 확인한 문서가 아님. 실제 제공 자료의 사용권은 별도 확인 |

Apache-2.0의 공개 조건 자체는 상업적 사용·수정·재배포를 허용하되 조건 준수를 요구한다. 그러나 이 사실만으로 모델 학습 데이터·개인정보·상표 등 별도 권리까지 모두 해결됐다고 보지 않는다. 서비스 제공과 모델 파일 자체를 고객에게 전달하는 경우도 구분한다.

## GPL·AGPL·LGPL·MPL 판정 주의

- 현재 Web/Python 목록에서 GPL·AGPL·LGPL이라고 선언된 최상위 패키지는 발견하지 못했다. **미확인 Backend 전이/OS/native 구성까지 해당 계열이 없다는 뜻은 아니다.**
- MPL 항목은 실제 발견됐다. [Mozilla FAQ](https://www.mozilla.org/en-US/MPL/2.0/FAQ/) 기준으로 서버 내부 실행과 사용자에게 JS/바이너리 복사본을 전달하는 경우를 구분한다. minified JavaScript를 배포하면 소스 제공 안내 등 해당 조건 검토가 필요하다.
- LGPL은 동적 링크라서 항상 면제되는 것이 아니다. 선택 버전과 배포 방식별 라이브러리 교체·수정·고지 조건을 확인한다. [GNU Java/LGPL 안내](https://www.gnu.org/licenses/lgpl-java.html).
- AGPL 구성요소가 나중에 발견되면 네트워크 이용자에 대한 소스 제공 조건까지 검토한다. [AGPL 원문](https://www.gnu.org/licenses/agpl-3.0.html). 이번 조사에서는 적용 대상의 존재를 확정하지 않았다.
- 라이선스 미확인은 위반 확정도, 허가 확정도 아니다. 출시 전 담당자·권리 검토자가 적용 여부를 결정한다.

## 후속 점검 상태

기존 번들 Java 21을 확인했으나 관측 가용 메모리 1,072MiB에서 Gradle 실행을 보류했다. 따라서 세 classpath 전체 개수와 실제 선택 버전 차이는 미확인이다. [상세 상태](backend-resolution-status.md), [고지 요구사항](notice-requirements.md)을 참조한다. 이 보류를 라이선스 위반 확정으로 해석하지 않는다.
