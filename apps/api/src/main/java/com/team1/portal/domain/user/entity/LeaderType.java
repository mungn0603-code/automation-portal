package com.team1.portal.domain.user.entity;

// 조직 단위·영역 리더 구분. 조회와 처리 권한은 각 업무 API에서 별도로 검사
public enum LeaderType {
    ORG_UNIT,
    AREA
}
