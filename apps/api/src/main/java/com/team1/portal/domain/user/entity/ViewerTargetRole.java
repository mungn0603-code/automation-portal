package com.team1.portal.domain.user.entity;

// 열람할 화면 구분. 해당 역할의 쓰기 권한을 부여하지 않음
public enum ViewerTargetRole {
    ASSIGNEE,
    LEADER,
    ADMIN
}
