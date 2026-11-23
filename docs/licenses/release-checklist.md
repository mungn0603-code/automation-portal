# 배포 고지 및 출시 전 체크리스트

## 배포물과 수신자 확정

- [ ] 실제 제출·배포 commit과 API/Web/NLP/Edge 이미지 digest·플랫폼을 기록한다.
- [ ] 서비스 접근만 제공하는지, 이미지·설치 파일·모델 캐시·소스 복사본을 외부에 전달하는지 구분한다.
- [ ] bootJar, Vite dist, NLP CPU wheel, 컨테이너 OS 패키지의 실제 포함 목록을 확보한다.
- [ ] dev/테스트 패키지가 최종 런타임에 없는지 확인한다. 빌드 이미지 자체를 배포하면 그 이미지도 점검한다.

## 라이선스·저작권 고지

- [ ] MIT·BSD·ISC 등은 저작권·조건·면책 고지를 보존한다. 허용적 라이선스도 고지 의무가 없어지는 것은 아니다.
- [ ] Apache-2.0은 라이선스 사본, 해당 저작권·고지 및 존재하는 NOTICE를 보존하고 수정 표시가 필요한지 확인한다. 없는 NOTICE를 만들어 원저자 고지인 것처럼 쓰지 않는다.
- [ ] 모델 두 개와 기반 모델의 라이선스·저작권·NOTICE 유무를 확인한다. 가중치를 전달하면 모델 동봉 고지도 준비한다.
- [ ] LGPL/GPL 및 예외 조건이 있는 배포물은 소스 제공·교체 가능성 등 해당 의무 이행 방법을 기록한다.
- [ ] MPL 해당 파일/바이너리를 전달하는 경우 수신자의 소스 접근 방법과 수정 파일 조건을 확인한다.
- [ ] CC-BY 데이터는 저작자·출처·라이선스·변경 표시의 적용 범위를 확인한다.
- [ ] 실제 배포물에서 수집한 THIRD_PARTY_NOTICES 및 LICENSE 모음을 제출·배포 패키지에 포함한다.
- [ ] Web이 브라우저로 전달하는 코드의 고지를 확인할 수 있는 위치를 정한다. 이번 작업은 UI나 번들을 수정하지 않았다.

## 출시 승인 및 운영

- [ ] 학습 데이터·모델 상업 이용 관련 미확인 사항을 NLP 담당자·권리 검토자가 확인한다.
- [ ] 추가/변경 라이브러리 PR에 사용 이유·정확한 버전·라이선스·고지 영향을 기록한다(#98 원문 요구).
- [ ] 소스/lock/이미지 변경 시 목록을 갱신하고 담당자가 변경분을 검토한다.
- [ ] 이 문서의 체크박스는 실제 증적이 확보된 뒤 체크한다. 목록 작성만으로 충족 처리하지 않는다.

근거 원문: [Apache-2.0](https://apache.org/licenses/LICENSE-2.0.html), [MIT](https://spdx.org/licenses/MIT.html), [BSD-3-Clause](https://spdx.org/licenses/BSD-3-Clause.html), [MPL FAQ](https://www.mozilla.org/en-US/MPL/2.0/FAQ/), [CC-BY-4.0](https://creativecommons.org/licenses/by/4.0/), [PostgreSQL License](https://www.postgresql.org/about/licence/), [Temurin FAQ](https://adoptium.net/docs/faq/).

이 체크리스트는 미확인 조건을 해결하기 위한 절차이며, 라이선스의 전체 조항이나 법률 검토를 대신하지 않는다.

## 항목별 수집 진행 상태

[notice-requirements.csv](notice-requirements.csv)에 366개 목록 행의 공식 원문 출처와 요구사항을 연결했다. `package_notice_presence` 및 `copyright_text`는 실제 artifact 미검사로 미확인이다. 이를 최종 고지 묶음으로 배포하지 말고, artifact 수집 후 각 상태를 증적으로 갱신한다.
