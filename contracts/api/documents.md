# 문서 API

PDF·외부 링크 문서의 등록·조회·교체·버전 복원·삭제와 PDF 본문 구절 검색을 제공한다. 템플릿 연결은 [과정·템플릿 API](courses-and-templates.md)의 **8. 템플릿 태그·연결 문서**를 따른다.

## 공통

ID는 문자열이다. 목록은 page=0, size=20 기본값이며 size는 1~100이다. 성공·오류 응답은 `Cache-Control: no-store`다. 변경 요청에는 세션 쿠키와 허용된 Origin이 필요하다.

| 메서드·경로 | 권한·용도 |
| --- | --- |
| GET /api/admin/document-types | 관리자, 활성 문서 종류 선택. `{"items":[{"id":"1","name":"안내"}]}` |
| POST /api/admin/documents | 관리자, PDF·메타데이터 등록 |
| POST /api/admin/documents/links | 관리자, 외부 링크·메타데이터 JSON 등록 |
| GET /api/documents?businessId=1 | 활성 사용자, 선택한 활성 사업의 공통·지정 문서 목록 |
| POST /api/documents/search | 활성 사용자, 선택한 활성 사업의 PDF 본문 구절 검색 |
| GET /api/admin/documents?state=active | 관리자, 전체 미삭제 문서. state=deleted는 삭제·정리 상태 |
| GET /api/documents/{documentId}/file?businessId=1 | 활성 사용자, 선택 사업에 공개된 미삭제 PDF 열람 |
| GET /api/admin/documents/{documentId}/file | 관리자, 사업 활성 여부와 무관한 미삭제 PDF 열람 |
| POST /api/admin/documents/{documentId}/file | 관리자, 현재 내용 판 확인 후 PDF 교체 |
| POST /api/admin/documents/{documentId}/versions/{targetRevision}/restore | 관리자, 과거 PDF를 새 현재 판으로 복원 |
| GET /api/documents/{documentId}/versions?businessId=1 | 활성 사용자, 현재 공개 범위의 버전 목록 |
| GET /api/admin/documents/{documentId}/versions | 관리자, 미삭제 문서의 버전 목록 |
| GET /api/documents/{documentId}/versions/{contentRevision}/file?businessId=1 | 활성 사용자, 현재 공개 범위의 과거 PDF 열람 |
| GET /api/admin/documents/{documentId}/versions/{contentRevision}/file | 관리자, 미삭제 문서의 과거 PDF 열람 |
| GET /api/admin/documents/{documentId}/deletion-context | 관리자, 삭제 확인용 현재 판·근거 Q&A 수 |
| DELETE /api/admin/documents/{documentId}?contentRevision=1 | 관리자, 현재 내용 판을 확인해 삭제 |
| POST /api/admin/documents/{documentId}/retry-index | 관리자, 색인 또는 삭제 정리 재시도 |

일반 사용자는 문서 자체의 사업 공개 범위를 적용한다. 다른 사업·삭제 문서의 파일은 404다. 관리자 화면 열람 전용 계정은 관리자 API를 호출할 수 없다.

## PDF 본문 구절 검색

`POST /api/documents/search`에 세션 쿠키와 허용된 Origin을 보내고, JSON 본문에 검색 조건을 지정한다.

```json
{"businessId":"1","query":"출장비 정산","limit":10,"offset":0}
```

| 필드 | 조건 |
| --- | --- |
| businessId | 필수. 활성 사업의 문자열 ID |
| query | 필수. 공백이 아닌 1~500자 |
| limit | 반환할 최대 구절 수. 기본 10, 범위 1~50 |
| offset | 건너뛸 구절 수. 기본 0, 0 이상 |

- 선택 사업에 공개된 미삭제 `READY` PDF만 검색한다. 교체·복원 후 재색인 중이거나 실패한 PDF와 외부 링크는 검색 대상에서 제외한다.
- 결과는 유사도 내림차순이다. 한 문서에서 여러 구절을 반환할 수 있으며, `page`는 1부터 시작한다.
- `notIndexedDocumentIds`에는 검색 가능한 PDF 중 NLP 색인에 없는 문서 ID를 반환한다. 검색 가능한 PDF가 없으면 빈 결과를 반환한다.
- `hasMore`는 NLP 검색 결과에 다음 구절이 있는지 나타낸다. 다음 요청의 `offset`은 기존 `offset + limit`이다. 검색 중 문서가 교체되거나 접근 범위에서 벗어나면 해당 구절이 빠져 결과 수가 `limit`보다 적을 수 있다.
- 사업이 없거나 비활성이면 404다. NLP 응답 형식 오류는 502, 연결 실패·일시 사용 불가는 503, 응답 시간 초과는 504다.
- 검색어는 질문 기록에 저장하지 않는다.

```json
{
  "results": [
    {"documentId":"12","documentTitle":"출장 규정","page":3,"quote":"출장비는 귀임 후 7일 안에 정산합니다.","score":0.8123}
  ],
  "hasMore":false,
  "notIndexedDocumentIds":["15"]
}
```

## PDF 등록

요청은 `multipart/form-data`이며 두 파트를 함께 전송한다.

| 파트 | 형식 | 내용 |
| --- | --- | --- |
| metadata | application/json | 아래 문서 정보 |
| file | PDF 파일 | 비어 있지 않은 PDF. 기본 최대 10MiB |

```json
{
  "title": "업무 안내서",
  "documentTypeId": "1",
  "businessScope": "SELECTED",
  "businessIds": ["2"],
  "effectiveDate": "2026-11-13"
}
```

- title: 공백이 아닌 최대 255자. 미삭제 문서 사이에서 중복 불가.
- documentTypeId: 활성 문서 종류 ID.
- businessScope: ALL 또는 SELECTED. ALL이면 businessIds는 빈 목록, SELECTED이면 중복 없는 활성 사업 ID 1개 이상.
- effectiveDate: ISO 날짜. 생략·null이면 미지정.

브라우저에서는 `FormData`에 JSON Blob과 파일을 넣고 전체 요청의 Content-Type은 직접 지정하지 않는다.
성공은 `201 Created`와 `{"id":"7","indexStatus":"PENDING"}`이다. 등록은 색인 완료를 뜻하지 않는다.

## 외부 링크 등록

`POST /api/admin/documents/links`에 `application/json`으로 전송한다.
PDF 등록과 같은 title·documentTypeId·businessScope·businessIds·effectiveDate와 externalUrl을 받는다.

```json
{
  "title": "외부 업무 안내",
  "documentTypeId": "1",
  "businessScope": "SELECTED",
  "businessIds": ["2"],
  "effectiveDate": null,
  "externalUrl": "https://example.com/manual"
}
```

externalUrl은 최대 2048자의 HTTP(S) 스킴과 호스트가 있는 절대 주소이며,
사용자명·비밀번호가 포함된 주소는 거부한다. 주소의 접근 가능 여부는 검사하지 않는다.
성공은 `201 Created`와 `{"id":"7","indexStatus":"READY"}`다.
READY는 링크 등록 상태이며, 서버의 외부 본문 수집·검색 색인을 뜻하지 않는다.
파일명·파일 크기·쪽수는 null이며, PDF 파일 열람 API 대신 externalUrl로 연다.

## 목록·PDF 열람

목록은 `{items,page,size,totalElements,totalPages}`이며 문서 ID 내림차순이다. items에는 id·title·pageCount·fileSizeBytes·updatedAt·createdBy·documentTypeId·documentTypeName·effectiveDate·sourceType·originalFilename·externalUrl·businessScope·businessIds·contentRevision·indexStatus·indexError·deletedAt·cleanupPending을 제공한다. 저장 키·물리 경로는 반환하지 않는다.

- pageCount: PDF 전체 쪽수. 색인 성공 시 수집하며, 기존 미수집 문서·색인 전·외부 링크는 null이다.
- fileSizeBytes: 업로드한 원본의 실제 바이트 수. 기존 미수집 문서와 외부 링크는 null이다.
- updatedAt: 문서 최종 수정 시각. 색인 진행·재시도만으로 변경되지 않는다.
- createdBy: 최초 등록자의 문자열 id와 현재 표시 이름 name이다.

기존 파일의 쪽수는 색인 재시도 성공 후 채워진다. 파일 크기의 기존 데이터 일괄 보정은 지원하지 않는다.

PDF는 `application/pdf`, `Content-Disposition: inline`, `X-Content-Type-Options: nosniff`로 반환한다. 브라우저 PDF 뷰어의 Range 요청을 지원한다. PDF 원본 열람은 색인 성공 여부와 무관하며 LINK 항목에는 파일 열람 API를 사용할 수 없다.

## PDF 교체·버전 열람

`POST /api/admin/documents/{documentId}/file`은 관리자 전용 multipart 요청이다.
metadata JSON에 현재 `{"contentRevision":1}`을 보내고 file 파트에 새 PDF를 넣는다.
파일 조건은 최초 등록과 같다. 성공은 200과 `{"id":"7","contentRevision":2,"indexStatus":"PENDING"}`다.
문서 ID·제목·공개 범위·시행일·최초 등록자는 유지하고, 새 파일과 수정일·크기를 반영한다.
이전 원본을 보존하며 쪽수는 새 판의 색인 성공 전까지 null이다.
오래된 내용 판과 LINK 문서는 409, 삭제되거나 없는 문서는 404다.
실패하면 기존 파일과 내용 판을 유지한다.

버전 목록은 일반·관리자 경로 모두 `{items,page,size,totalElements,totalPages}`이며 내용 판 내림차순이다.
page·size 조건은 문서 목록과 같다. items는 아래 필드를 제공하며 내부 저장 키는 반환하지 않는다.

| 필드 | 의미 |
| --- | --- |
| contentRevision / current | 내용 판과 현재 판 여부 |
| sourceType / originalFilename / externalUrl | FILE·LINK 종류와 해당 판의 파일명 또는 외부 주소 |
| effectiveDate | 해당 판의 시행일, 없으면 null |
| fileSizeBytes / pageCount | 해당 판의 크기·쪽수, 미수집·LINK이면 null |
| createdBy / createdAt | 해당 판 등록자 ID·현재 이름과 등록 시각 |

버전 PDF는 현재 PDF와 같은 Range·인증 열람을 지원한다.
일반 사용자는 열람 시점의 활성 사업과 현재 문서 공개 범위로 검사한다.
삭제 문서는 모든 판의 목록·열람을 차단하며, 없는 판·파일은 404, LINK 판의 PDF 요청은 409다.
기존 Q&A·의도 참조는 같은 문서 ID를 유지하며,
교체로 달라진 원문·쪽수에 맞춰 기존 Q&A의 출처 쪽수를 자동 수정하지 않는다.

### 과거 PDF 복원

관리자가 `POST /api/admin/documents/{documentId}/versions/{targetRevision}/restore`에
`application/json` 본문으로 현재 `{"contentRevision":2}`를 보낸다.
예를 들어 현재 2판에서 1판을 선택하면 1·2판을 유지하고 1판 원본·시행일을 참조하는 3판을 생성한다.
새 판의 등록자·시각을 기록한다. 응답은 교체와 같은 200·새 내용 판·PENDING이다.
문서 ID·제목·공개 범위·최초 등록자는 유지하고 쪽수는 재색인 성공 후 채운다.

현재 판 선택·현재 contentRevision 불일치·LINK 문서/판은 409다.
삭제된 문서·없는 과거 판·유실된 파일은 404다. targetRevision은 1 이상이어야 한다.
이 API는 미삭제 문서의 과거 파일 복원이며, 삭제 문서를 다시 노출하는 기능과는 다르다.

## 삭제 확인 정보

`GET /api/admin/documents/{documentId}/deletion-context`는 관리자 전용이며,
미삭제 문서의 `{"id":"7","title":"업무 안내서","contentRevision":2,"referencingQaCount":3}`을 반환한다.
referencingQaCount는 조회 시점에 이 문서를 출처로 참조하는 전체 Q&A 수이며 비활성도 포함한다.
삭제해도 해당 Q&A 자체는 유지된다. 없는 문서·삭제된 문서는 404다.
contentRevision은 실제 DELETE 요청에 전달한다.

## 색인·삭제·복구

등록 커밋 뒤 PDF를 DB 문서 ID로 NLP에 색인한다. 성공은 READY, 대기는 PENDING/PROCESSING, 오류는 FAILED다. 스캔 PDF 등 텍스트가 없으면 UNSUPPORTED/NO_TEXT로 표시하고 검색에서 제외한다. 원본 PDF는 계속 열람할 수 있다.

일시 장애는 1·5·30초 뒤, 이후 1분 간격으로 재시도한다. 잘못된 PDF·텍스트 없음·인증·응답 오류·원본 파일 없음은 원인을 확인한 뒤 재시도 API를 사용한다. 서버가 중간에 종료되면 임대한 실행권 만료 뒤 작업을 복구한다. 같은 내용 판의 수동 재시도도 이전 응답이 새 예약을 덮어쓰지 않는다.

삭제 성공은 빈 `202 Accepted`다. 즉시 목록·열람·검색 허용 목록에서 제외하고 NLP 색인과 현재·이전 판의 파일을 비동기로 정리한다. 문서 메타데이터·기존 Q&A/의도 참조·감사는 보존한다. 오래된 contentRevision은 409, 재삭제는 404다. 삭제 목록의 cleanupPending·indexError로 정리 결과를 확인한다. 늦게 완료된 이전 색인이 남지 않도록 삭제된 ID는 분 단위로 재정리한다.

삭제된 문서와 같은 제목으로 새 문서를 등록할 수 있다. 새 ID로 등록되며 기존 Q&A·의도·버전 참조는
삭제된 원래 ID에 유지된다. 새 문서로 자동 연결하지 않으며 삭제 문서 자체를 다시 노출하는 복원 API는 지원하지 않는다.

재시도 성공도 빈 202이며 완료는 아니다. 원본 내용 판은 유지한다. 자동 색인을 비활성화한 서버에서는 예약만 남는다. NLP 데이터 폴더가 유실됐다면 파일을 복원하거나 재시도 API로 다시 색인한다.

기존 시드 PDF 4개도 같은 DB ID로 색인하며 공유 시드 원본은 삭제하지 않는다.

## 오류·설정

공통 오류 형식을 따르며 400 입력·파일 오류, 401 세션 오류, 403 권한·계정·Origin 오류, 404 접근 가능한 문서·파일·활성 문서 종류 없음, 409 미삭제 제목 중복·내용 판 충돌·LINK에 대한 파일 처리, 500 저장 오류다.
색인 오류에는 INVALID_FILE·NO_TEXT·UNAUTHORIZED·BAD_RESPONSE·RETRYABLE·FILE_NOT_FOUND·FILE_ERROR·INTERNAL_ERROR 같은 원문 없는 코드만 제공한다.

파일 경로·생성 시점·색인 환경변수는 [백엔드 실행 안내](../../docs/development/backend-local.md)의 **문서 파일 저장 폴더** 절을 따른다. DB 구조는 [Spring 저장 구조](nlp-spring-storage.md)의 **2. 문서와 공개 사업** 절을 참고한다.

문서 종류의 이름·순서·숨김 설정과 전체 관리 목록은 [목록 관리 API](list-management.md)의 **문서 종류 관리** 절을 따른다.
