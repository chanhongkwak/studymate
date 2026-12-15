# 회원 탈퇴와 스터디장 위임이 동시에 들어오면 누가 스터디장이 될까?

**탈퇴한 회원이 진행 중인 스터디의 장으로 남아서는 안 된다.** 이 규칙은 회원이 직접 스터디를 만들 때도, 기존 스터디장이 다른 회원에게 권한을 넘길 때도 적용된다.

## 탈퇴할 때 한 번 확인하면 충분할까?

스터디장 A가 회원 B에게 권한을 넘기는 순간 B도 계정 탈퇴를 요청했다고 가정하자. 아래는 두 요청이 서로의 변경을 확인하지 못할 때 발생할 수 있는 상황이다.

| 순서 | A의 위임 요청 | B의 탈퇴 요청 |
| --- | --- | --- |
| 1 | B가 활성 회원임을 확인한다. | |
| 2 | | B가 관리하는 스터디가 없음을 확인한다. |
| 3 | | B의 탈퇴를 처리하고 커밋한다. |
| 4 | 앞서 읽은 정보를 근거로 스터디장을 B로 변경한다. | |

탈퇴는 회원 행을, 위임은 스터디 행을 변경한다. 각 요청이 자기 작업을 하나의 트랜잭션으로 처리해도 서로 다른 행에 기록하므로 두 판단이 모두 통과할 수 있다. 스터디 생성 시에도 회원 상태를 확인한 직후 탈퇴가 처리되면 같은 문제가 생긴다.

## 세 요청이 같은 회원 행에서 기다리도록 변경

[PR #100](https://github.com/chanhongkwak/studymate/pull/100)에서 스터디 생성자와 위임 대상자를 조회할 때도 탈퇴 처리와 같은 [회원 조회 메서드](../../src/main/java/com/studymate/member/infrastructure/JpaMemberRepository.java)를 사용하도록 변경했다. `findByIdForUpdate`는 `PESSIMISTIC_WRITE`로 회원 행을 잠근다.

| 요청 | 잠그는 대상과 잠금 획득 후 확인하는 조건 |
| --- | --- |
| [계정 탈퇴](../../src/main/java/com/studymate/member/application/MemberService.java) | 탈퇴할 회원을 잠근 뒤 `existManagedOngoingStudy`로 관리 중인 스터디가 있는지 확인한다. 모집을 마쳤어도 진행 중이면 탈퇴를 거절한다. |
| [스터디 생성](../../src/main/java/com/studymate/study/application/service/StudyService.java) | `create`에서 생성자를 잠근 뒤 `deletedAt`을 확인한다. |
| [스터디장 위임](../../src/main/java/com/studymate/study/application/service/StudyService.java) | `transferLeadership`에서 스터디를 먼저 잠그고 기존 스터디장의 권한을 확인한다. 이어서 **위임받을 회원**을 잠근 뒤 `deletedAt`을 확인한다. |

위 예시에서 두 요청이 공통으로 접근하는 대상은 B다. A만 잠그면 B의 탈퇴를 기다리지 않는다. 스터디 행만으로도 해결하기 어렵다. 새 스터디를 만들 때는 아직 잠글 스터디 행이 없기 때문이다.

잠금을 얻은 뒤 무엇을 검사하는지도 중요하다. B가 먼저 탈퇴하면 회원 행은 남지만 `deletedAt`에 값이 생긴다. 위임 요청은 이 값을 보고 중단한다. 반대로 위임이 먼저 끝나면 B의 회원 상태는 여전히 활성 상태다. 이때 탈퇴 요청을 막는 조건은 B가 관리하는 스터디의 존재 여부다.

## PostgreSQL에서 두 실행 순서 검증

[MemberStudyPolicyPostgresIntegrationTest](../../src/test/java/com/studymate/memberstudy/MemberStudyPolicyPostgresIntegrationTest.java)의 `orderedRace`는 첫 요청을 커밋 직전에 멈추고 두 번째 요청을 실행한다. PostgreSQL의 `pg_stat_activity`에서 잠금 대기를 확인한 뒤 첫 요청을 진행시켜 두 실행 순서를 검증한다.

| 먼저 처리된 요청 | 뒤따른 요청 | 검증한 최종 상태 |
| --- | --- | --- |
| 탈퇴 성공 200 | 생성 거절 404 | 회원은 탈퇴 상태이며 새 스터디와 활성 참여 기록이 없다. |
| 생성 성공 201 | 탈퇴 거절 409 | 회원은 활성 상태이며 스터디와 참여 기록이 각각 한 건이다. |
| 탈퇴 성공 200 | 위임 거절 404 | 위임 대상자는 탈퇴 상태이며 기존 스터디장과 스터디 정보가 유지된다. |
| 위임 성공 200 | 탈퇴 거절 409 | 위임 대상자는 활성 상태로 새 스터디장이 된다. |

`accountDeletionAndStudyCreationSerializeBothWays`와 `accountDeletionAndLeadershipTransferSerializeBothWays`는 응답 코드와 저장된 상태를 대조하고, 마지막에 `assertNoDeletedLeader()`로 탈퇴한 회원이 진행 중인 스터디장으로 남지 않았는지 확인한다.
