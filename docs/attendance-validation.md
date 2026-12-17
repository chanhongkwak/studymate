# Render 배포 환경에서 QR 출결 검증

2026년 12월 17일, Render에 배포한 StudyMate API에서 **세 명 모두 정상 출석(`PRESENT`)**으로 판정됐습니다. 각 계정으로 `GET /attendance/me`를 호출해 입실·퇴실 시각과 회차별 판정을 확인했습니다.

| 참여자 | 입실 시각(KST) | 퇴실 시각(KST) | 최종 판정 |
| --- | --- | --- | --- |
| 스터디장(QR 담당자) | 22:02:01 | 22:50:08 | `PRESENT` |
| 스터디원 1 | 22:02:03 | 22:50:06 | `PRESENT` |
| 스터디원 2 | 22:02:04 | 22:50:07 | `PRESENT` |

## 검증 조건

기존 19시 예약은 그대로 두고 API로 별도 모임과 예약을 만들었습니다. 사전 예약 제한이 있어 Render PostgreSQL에서 테스트 모임과 예약의 시작·종료 시각만 당일 22:00~23:00(KST)로 맞췄습니다. 따라서 이번 결과는 이미 확정된 예약의 출결 흐름을 검증하며, 당일 예약 생성 가능 여부는 다루지 않습니다.

입실·퇴실 시각은 직접 수정하지 않았습니다. QR 스캔은 발급받은 토큰을 스캔 API에 전달하는 방식으로 검증했으며, 휴대폰 카메라의 이미지 인식은 검증 범위에서 제외했습니다.

## 요청 순서

아래 경로는 [예약 API](../src/main/java/com/studymate/reservation/presentation/controller/ReservationController.java)의 공통 경로 `/api/studies/{studyId}/reservations/{reservationId}` 뒤에 붙습니다.

1. **입실** — 담당자가 `POST /attendance/qr/open`으로 QR을 열고 `POST /attendance/operator/check-in`으로 입실했습니다. 스터디원 두 명은 담당자가 `POST /attendance/qr`로 발급한 토큰을 각자 `POST /attendance/qr/scan`에 제출했습니다. 응답으로 받은 개인별 입실 권한을 `POST /attendance/check-in`에 사용했습니다.
2. **중간 조회** — 22시 44분에 세 계정 모두 입실 시각이 유지되고 퇴실 시각은 비어 있음을 확인했습니다.
3. **퇴실** — 22시 50분 이후 스터디원 두 명이 새 QR을 스캔해 각각 `CHECK_OUT` 권한을 받고 `POST /attendance/check-out`으로 퇴실했습니다. 담당자는 마지막으로 `POST /attendance/operator/check-out`을 호출했습니다.
4. **결과 조회** — 세 계정으로 본인 출결을 다시 조회해 위 표의 시각과 판정을 확인했습니다.

## 왜 22시 50분까지 기다렸나?

[출결 판정 로직](../src/main/java/com/studymate/reservation/application/service/ReservationAttendanceService.java)에 따르면 이 회차에서 22시 11분 전에 입실한 사람이 22시 50분 전에 퇴실하면 조퇴(`LEAVE_EARLY`)입니다. 세 명 모두 22시 2분에 입실했고 종료 10분 전인 22시 50분을 지나 퇴실해 정상 출석 조건을 충족했습니다.

같은 흐름을 로컬에서 확인하려면 [README의 실행 방법](../README.md#한-모임이-예약되기까지)에 따라 `./scripts/test-mvp.ps1 -Suite Mvp`를 실행합니다. [MVP 통합 테스트](../src/test/java/com/studymate/mvp/MvpFlowPostgresIntegrationTest.java)는 임시 PostgreSQL을 사용하고 모임 시각을 제어하므로 실제 퇴실 시각까지 기다릴 필요가 없습니다.
