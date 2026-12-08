package com.studymate.study.application.service;

import com.studymate.global.exception.ConflictException;
import com.studymate.global.exception.ForbiddenException;
import com.studymate.global.exception.NotFoundException;
import com.studymate.meeting.domain.Meeting;
import com.studymate.meeting.domain.MeetingRepository;
import com.studymate.meeting.domain.MeetingStatus;
import com.studymate.member.domain.Member;
import com.studymate.member.domain.MemberRepository;
import com.studymate.member.domain.MemberStatus;
import com.studymate.reservation.domain.reservation.ReservationRepository;
import com.studymate.study.application.dto.request.StudyCreateRequest;
import com.studymate.study.application.dto.request.StudyLeadershipTransferRequest;
import com.studymate.study.application.dto.request.StudyStatusUpdatedRequest;
import com.studymate.study.application.dto.request.StudyUpdateRequest;
import com.studymate.study.application.dto.response.StudyResponse;
import com.studymate.study.domain.Study;
import com.studymate.study.domain.StudyMember;
import com.studymate.study.domain.StudyMemberRepository;
import com.studymate.study.domain.StudyMemberStatus;
import com.studymate.study.domain.StudyRepository;
import com.studymate.study.domain.StudyStatus;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StudyService {

    private final StudyRepository studyRepository;
    private final MemberRepository memberRepository;
    private final StudyMemberRepository studyMemberRepository;
    private final MeetingRepository meetingRepository;
    private final ReservationRepository reservationRepository;

    private static final ZoneId KOREA_ZONE = ZoneId.of("Asia/Seoul");

    @Transactional
    public StudyResponse create(UUID memberId, StudyCreateRequest request) {
        if (memberId == null) {
            throw new IllegalArgumentException("회원 ID는 필수입니다.");
        }

        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new NotFoundException("회원을 찾을 수 없습니다."));

        if (member.getDeletedAt() != null) {
            throw new NotFoundException("회원을 찾을 수 없습니다.");
        }

        if (member.getStatus() != MemberStatus.ACTIVE) {
            throw new ForbiddenException("활성 회원만 스터디를 생성할 수 있습니다.");
        }

        if (request.maxMembers() == null) {
            throw new IllegalArgumentException("스터디 정원은 필수입니다.");
        }

        Study study = new Study(
                request.title(),
                request.description(),
                member.getId(),
                request.maxMembers(),
                request.activityRegion()
        );

        studyRepository.save(study);

        StudyMember leader = StudyMember.createLeader(
                study.getId(),
                study.getLeaderMemberId()
        );

        studyMemberRepository.save(leader);

        return StudyResponse.from(study);
    }

    @Transactional
    public StudyResponse update(
            UUID studyId,
            UUID memberId,
            StudyUpdateRequest request
    ) {
        if (studyId == null) {
            throw new IllegalArgumentException("스터디 ID는 필수입니다.");
        }
        if (memberId == null) {
            throw new IllegalArgumentException("회원 ID는 필수입니다.");
        }

        Member member = memberRepository.findByIdAndDeletedAtIsNull(memberId)
                .orElseThrow(() ->
                        new NotFoundException("회원을 찾을 수 없습니다."));

        if (member.getStatus() != MemberStatus.ACTIVE) {
            throw new ForbiddenException("활성 회원만 스터디를 수정할 수 있습니다.");
        }

        Study study = studyRepository.findByIdForUpdate(studyId)
                .orElseThrow(() ->
                        new NotFoundException("스터디를 찾을 수 없습니다."));

        if (!study.getLeaderMemberId().equals(memberId)) {
            throw new ForbiddenException("스터디장만 수정할 수 있습니다.");
        }

        if (request.maxMembers() != null) {
            long activeMemberCount =
                    studyMemberRepository.countByStudyIdAndStatus(
                            studyId,
                            StudyMemberStatus.ACTIVE
                    );

            if (request.maxMembers() < activeMemberCount) {
                throw new ConflictException(
                        "스터디 정원은 현재 참여 인원보다 작을 수 없습니다."
                );
            }
        }
        study.update(
                request.title(),
                request.description(),
                request.maxMembers(),
                request.activityRegion(),
                memberId
        );

        return StudyResponse.from(study);
    }

    @Transactional(readOnly = true)
    public StudyResponse getStudy(UUID studyId) {
        if (studyId == null) {
            throw new IllegalArgumentException("스터디 ID는 필수입니다.");
        }

        Study study = studyRepository.findByIdAndDeletedAtIsNull(studyId)
                .orElseThrow(() ->
                        new NotFoundException("스터디를 찾을 수 없습니다."));

        return StudyResponse.from(study);
    }

    @Transactional(readOnly = true)
    public Page<StudyResponse> getStudies(int page, int size) {
        if (page < 0) {
            throw new IllegalArgumentException("페이지 번호는 0 이상이어야 합니다.");
        }

        if (size < 1 || size > 100) {
            throw new IllegalArgumentException(
                    "페이지 크기는 1 이상 100 이하여야 합니다."
            );
        }

        Pageable pageable = PageRequest.of(
                page,
                size,
                Sort.by(
                        Sort.Order.desc("createdAt"),
                        Sort.Order.desc("id")
                )
        );

        Page<Study> studies =
                studyRepository.findAllByDeletedAtIsNull(pageable);

        return studies.map(StudyResponse::from);
    }

    @Transactional
    public void delete(UUID studyId, UUID memberId) {
        if (studyId == null) {
            throw new IllegalArgumentException("스터디 ID는 필수입니다.");
        }
        if (memberId == null) {
            throw new IllegalArgumentException("회원 ID는 필수입니다.");
        }

        Member member = memberRepository.findByIdAndDeletedAtIsNull(memberId)
                .orElseThrow(() ->
                        new NotFoundException("회원을 찾을 수 없습니다."));

        if (member.getStatus() != MemberStatus.ACTIVE) {
            throw new ForbiddenException("활성 회원만 스터디를 삭제할 수 있습니다.");
        }

        Study study = studyRepository.findByIdForUpdate(studyId)
                .orElseThrow(() ->
                        new NotFoundException("스터디를 찾을 수 없습니다."));

        if (!study.getLeaderMemberId().equals(memberId)) {
            throw new ForbiddenException("스터디장만 삭제할 수 있습니다.");
        }

        if (reservationRepository.existsFutureConfirmedReservation(
                studyId,
                LocalDateTime.now(KOREA_ZONE)
        )) {
            throw new ConflictException(
                    "시작 전인 확정 예약이 있어 예약 취소 처리 후 삭제해야 합니다."
            );
        }

        study.delete(memberId);
    }

    @Transactional
    public StudyResponse changeStatus(
            UUID studyId,
            UUID memberId,
            StudyStatusUpdatedRequest request
    ) {
        if (studyId == null) {
            throw new IllegalArgumentException("스터디 ID는 필수입니다.");
        }
        if (memberId == null) {
            throw new IllegalArgumentException("회원 ID는 필수입니다.");
        }

        Member member = memberRepository.findByIdAndDeletedAtIsNull(memberId)
                .orElseThrow(() ->
                        new NotFoundException("회원을 찾을 수 없습니다."));

        if (member.getStatus() != MemberStatus.ACTIVE) {
            throw new ForbiddenException(
                    "활성 회원만 스터디 상태를 변경할 수 있습니다."
            );
        }

        Study study = studyRepository.findByIdForUpdate(studyId)
                .orElseThrow(() -> new NotFoundException("스터디를 찾을 수 없습니다."));

        if (!study.getLeaderMemberId().equals(memberId)) {
            throw new ForbiddenException("스터디장만 상태를 변경할 수 있습니다.");
        }

        if (study.getStatus() == request.status()) {
            return StudyResponse.from(study);
        }

        if (request.status() == StudyStatus.ENDED) {
            if (reservationRepository.existsFutureConfirmedReservation(
                    studyId,
                    LocalDateTime.now(KOREA_ZONE)
            )) {
                throw new ConflictException(
                        "시작 전인 확정 예약이 있어 예약 취소 처리 후 종료해야 합니다."
                );
            }
        }

        study.changeStatus(request.status(), memberId);

        if (study.getStatus() == StudyStatus.ENDED) {
            LocalDateTime endedAt = LocalDateTime.now(KOREA_ZONE);

            List<StudyMember> activeMembers =
                    studyMemberRepository.findAllByStudyIdAndStatus(
                            studyId, StudyMemberStatus.ACTIVE
                    );

            for (StudyMember studyMember : activeMembers) {
                studyMember.complete(memberId);
            }

            List<StudyMember> pendingApplications =
                    studyMemberRepository.findAllByStudyIdAndStatus(
                            studyId, StudyMemberStatus.PENDING_APPROVAL
                    );

            for (StudyMember application : pendingApplications) {
                application.cancelByStudyEnd(memberId);
            }

            List<Meeting> proposedMeetings =
                    meetingRepository.findAllByStudyIdAndStatusAndStartAtAfter(
                            studyId,
                            MeetingStatus.PROPOSED,
                            endedAt
                    );

            for (Meeting meeting : proposedMeetings) {
                meeting.cancel(memberId, endedAt);
            }
        }

        return StudyResponse.from(study);
    }

    @Transactional
    public StudyResponse transferLeadership(
            UUID studyId,
            UUID memberId,
            StudyLeadershipTransferRequest request
    ) {
        if (studyId == null) {
            throw new IllegalArgumentException("스터디 ID는 필수입니다.");
        }

        Study study = studyRepository.findByIdForUpdate(studyId)
                .orElseThrow(() -> new NotFoundException("스터디를 찾을 수 없습니다."));

        if (memberId == null) {
            throw new IllegalArgumentException("위임 요청자 ID는 필수입니다.");
        }

        Member member = memberRepository.findByIdAndDeletedAtIsNull(memberId)
                .orElseThrow(() -> new NotFoundException("위임 요청자를 찾을 수 없습니다."));

        if (request.newLeaderMemberId() == null) {
            throw new IllegalArgumentException("새 그룹장 ID는 필수입니다.");
        }

        if (!study.getLeaderMemberId().equals(memberId)) {
            throw new ForbiddenException("그룹장만 위임할 수 있습니다.");
        }

        Member newLeader = memberRepository.findByIdForUpdate(request.newLeaderMemberId())
                .orElseThrow(() -> new NotFoundException("위임 대상 회원을 찾을 수 없습니다."));

        if (newLeader.getDeletedAt() != null) {
            throw new NotFoundException("위임 대상 회원을 찾을 수 없습니다.");
        }

        if (newLeader.getStatus() != MemberStatus.ACTIVE) {
            throw new ConflictException("활성 상태인 회원에게만 그룹장을 위임할 수 있습니다.");
        }

        if (member.getStatus() != MemberStatus.ACTIVE) {
            throw new ForbiddenException("활성 회원만 그룹장을 위임할 수 있습니다.");
        }

        boolean participating =
                studyMemberRepository.existsByStudyIdAndMemberIdAndStatusIn(
                        studyId,
                        request.newLeaderMemberId(),
                        List.of(StudyMemberStatus.ACTIVE)
                );

        if (!participating) {
            throw new ConflictException("해당 스터디의 활동 중인 참여자에게만 위임할 수 있습니다.");
        }

        study.transferLeadership(request.newLeaderMemberId(), memberId);

        return StudyResponse.from(study);
    }
}
