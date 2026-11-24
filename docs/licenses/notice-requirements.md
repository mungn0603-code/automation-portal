# 실제 목록 기반 LICENSE·NOTICE 요구사항

## 자료의 성격

[항목별 요구사항 CSV](notice-requirements.csv)는 Web lock 287행, Python 58행, Backend 직접 선언 15행, 빌드 도구 4행, 모델 2행의 **366행**을 기존 목록과 일대일로 연결한다. Backend의 반복 configuration은 별도 행이며 전체 전이 패키지 수가 아니다. Docker OS 구성은 미확인이므로 이 표에 가상의 패키지 행을 만들지 않았다.

이 CSV는 선언/원문에 근거한 요구사항 목록이다. 실제 artifact에서 저작권 원문·NOTICE를 수집한 최종 THIRD_PARTY_NOTICES 묶음이 아니다. 각 행의 NOTICE 존재 여부와 저작권 원문 수집 상태는 미확인으로 유지한다. 어떤 패키지에 NOTICE 파일이 '없다'고 단정하지 않는다.

## 라이선스별 요구사항과 적용 범위

| 라이선스·공식 원문 | 실제 목록의 예 | 요구사항·배포 범위 |
| --- | --- | --- |
| [MIT](https://spdx.org/licenses/MIT.html) | React, Lombok, FastAPI 등 | 적용되는 저작권·허가·면책 고지를 보존한다. 개발 도구 사용만으로 그 도구 전체가 runtime에 포함되는 것은 아니다. |
| [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0.txt) | Spring 직접 선언, springdoc, Flyway PostgreSQL, 모델 2개 | 배포 시 license 사본과 적용되는 기존 NOTICE·저작권 고지 및 필요한 변경 표시를 보존한다. 실제 NOTICE 유무는 선택 artifact를 확인해야 한다. |
| [BSD-2-Clause](https://spdx.org/licenses/BSD-2-Clause.html), [BSD-3-Clause](https://spdx.org/licenses/BSD-3-Clause.html), [ISC](https://spdx.org/licenses/ISC.html) | PostgreSQL JDBC, Python 패키지, Web 전이 항목 | 소스·바이너리 배포 조건에 따라 저작권·조건·면책 고지를 보존한다. BSD-3-Clause의 이름 사용 제한도 확인한다. |
| [MPL-2.0](https://www.mozilla.org/en-US/MPL/2.0/) | Web dev Lightning CSS 24행, Python tqdm의 복합 조건 | covered file/바이너리 복사본을 전달하는지 확인한다. 적용 대상 소스 제공과 안내 조건을 검토한다. 코드가 실행되는 서버 접근만 제공하는 경우와 JS/이미지를 전달하는 경우는 다르다. |
| [EPL-2.0](https://www.eclipse.org/legal/epl-2.0/) | JUnit launcher, JaCoCo | 테스트·도구라는 scope를 유지한다. 도구/개발 이미지도 재배포하면 해당 Program의 소스·license·고지 조건을 별도로 검토한다. |
| [CC-BY-4.0](https://creativecommons.org/licenses/by/4.0/legalcode), [BlueOak-1.0.0](https://blueoakcouncil.org/license/1.0.0) | caniuse-lite, minimatch | covered data/code의 전달 여부에 맞게 저작자·출처·license·변경 표시 등 해당 조건을 확인한다. |

MIT/Apache/BSD 등의 허용적 성격을 고지 의무 면제로 보지 않는다. AND/OR/WITH를 원문과 다르게 바꾸지 않는다. 같은 family라도 wheel/vendor 구성에는 추가 조건이 있을 수 있다. 표는 원문 전체를 대신하지 않는다.

## 런타임 포함과 개발 전용

- Backend: implementation/runtimeOnly는 runtime 후보, compileOnly/annotationProcessor와 test 계열은 개발·테스트 범위다. 최종 포함 여부는 실제 해결 그래프와 BOOT-INF/lib로 확인해야 한다.
- Web: dev=true 212행, runtime graph 75행이며 optional은 이 숫자와 중첩된다. 실제 dist에 포함되는 code/data는 미확인이다. 브라우저로 전달한 JS는 서버 내부 코드 실행과 구분한다.
- Python: runtime 후보 55개에는 OS marker 항목이 포함된다. pytest/httpx/psutil은 개발 추가 3개다. CPU wheel의 native bundle 고지는 이번에 수집하지 않았다.
- 모델: 기본 이미지에 가중치가 포함되지 않는 것과 캐시를 묶어 재배포하는 경우는 다르다. 모델 카드의 라이선스와 학습 데이터 조건은 별도 검토한다.
- Docker: 최종 digest·아키텍처·OS 패키지 목록이 없으므로 이미지 전체 고지/소스 의무를 완료 처리하지 않는다.

## SPDX 식별자와 고지 원문

Web/Python/Backend/build-tool/model CSV에 `spdx_expression`과 `spdx_scope`를 추가했다. 원래 선언·메타데이터 문자열은 유지했다. SciPy/SymPy 설명 괄호는 SPDX 식의 일부가 아니므로 별도 scope에서 한계를 명시했다. 모델 API의 소문자 apache-2.0은 표준 식별자 Apache-2.0으로 대응시켰다.

[SPDX 라이선스 목록](https://github.com/spdx/license-list-data/blob/main/json/licenses.json)과 [예외 목록](https://github.com/spdx/license-list-data/blob/main/json/exceptions.json)에 식별자가 있는지 확인했다. 이 검사는 라이선스 조합의 법적 호환성, 아티팩트의 정확한 적용 범위 또는 의무 이행을 인증하지 않는다.

## 실제 배포 전 수집할 자료

1. 검증한 버전·digest에 해당하는 LICENSE, 기존 NOTICE, 저작권 원문을 선택 JAR/wheel/npm artifact/image에서 수집한다.
2. 배포 채널별로 runtime·JS·개발 이미지·가중치 포함 범위를 확인하고 해당 자료를 묶는다.
3. MPL/EPL/GPL/LGPL/AGPL 관련 소스 제공·예외 조건은 실제 적용 artifact가 확인된 뒤 결정한다.
4. wheel native 라이브러리, OS 패키지, 모델 학습 데이터 관련 미확인 항목은 [잔여 검토](review-required.md)를 유지한다.
