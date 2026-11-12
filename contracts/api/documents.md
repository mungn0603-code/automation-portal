# 문서 API

현재 관리자 PDF 등록을 제공한다. 문서 종류 선택·목록·인증 열람·삭제와 NLP 색인 전송은 후속 구현이다. 외부 링크 등록·파일 교체·문서 버전 관리는 현재 지원하지 않는다.

## PDF 등록

`POST /api/admin/documents`

활성 관리자만 호출하며 허용된 `Origin`과 세션 쿠키가 필요하다. 요청은 `multipart/form-data`이며 다음 두 파트를 함께 전송한다.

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

- title: 공백이 아닌 최대 255자. 삭제된 문서를 포함해 제목이 중복되면 409다.
- documentTypeId: 활성 문서 종류 ID. 없거나 비활성이면 404다.
- businessScope: ALL 또는 SELECTED. ALL이면 businessIds는 빈 목록, SELECTED이면 중복 없는 활성 사업 ID 1개 이상이다.
- effectiveDate: ISO 날짜. 생략·null이면 시행일 미지정이다.

metadata 파트의 Content-Type을 `application/json`으로 지정한다. 브라우저에서는 `FormData`에 JSON Blob과 파일을 넣고 전체 요청의 Content-Type은 직접 지정하지 않는다.

성공은 `201 Created`, `Cache-Control: no-store`와 다음 응답이다.

```json
{"id":"7","indexStatus":"PENDING"}
```

파일·메타데이터 저장 성공이며 검색 가능 상태를 뜻하지 않는다. 현재 PDF 확장자·헤더·실제 크기를 검사하며 PDF 파싱·텍스트 유무 판정은 후속 NLP 색인에서 처리한다.
메타데이터·공개 사업·지식 판 증가·생성 감사는 같은 트랜잭션으로 저장한다. DB 롤백이 확정되면 생성한 파일을 정리한다. 커밋 결과가 불명확하면 파일을 보존한다.

오류는 공통 형식을 따르며 400 입력·파일 오류, 401 세션 오류, 403 권한·계정·Origin 오류, 404 문서 종류 없음·비활성, 409 제목 중복, 500 저장 실패다. 실패 응답을 받으면 저장 성공으로 표시하지 않는다.

파일 보관 폴더와 생성 시점은 [백엔드 실행 안내](../../docs/development/backend-local.md)의 **문서 파일 저장 폴더** 절을 따른다. DB 컬럼·문서 공개 범위는 [Spring 저장 구조](nlp-spring-storage.md)의 **2. 문서와 공개 사업** 절을 참고한다.
