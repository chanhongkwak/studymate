package com.studymate.member.application;

import com.studymate.global.exception.ConflictException;
import com.studymate.global.exception.NotFoundException;
import com.studymate.member.application.dto.request.MemberCreateRequest;
import com.studymate.member.application.dto.request.MemberUpdateRequest;
import com.studymate.member.application.dto.response.MemberResponse;
import com.studymate.member.domain.Member;
import com.studymate.member.domain.MemberRepository;
import com.studymate.study.domain.StudyRepository;
import com.studymate.wallet.application.dto.request.WalletCreateRequest;
import com.studymate.wallet.application.service.WalletService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberService {
    private final MemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;
    private final WalletService walletService;
    private final StudyRepository studyRepository;

    @Transactional
    public MemberResponse createMember(MemberCreateRequest memberCreateRequest) {
        if (memberRepository.existsByEmail(memberCreateRequest.email())) {
            throw new ConflictException("이미 사용 중인 이메일입니다.");
        }

        validateRawPassword(memberCreateRequest.password());

        String encodedPassword = passwordEncoder.encode(memberCreateRequest.password());

        Member member = new Member(memberCreateRequest.email(), encodedPassword,
                memberCreateRequest.nickname(), memberCreateRequest.activityRegion());

        Member savedMember = memberRepository.save(member);

        walletService.create(
                new WalletCreateRequest(savedMember.getId()),
                savedMember.getId()
        );

        return MemberResponse.from(savedMember);
    }

    @Transactional
    public MemberResponse updateMember(UUID memberId, MemberUpdateRequest memberUpdateRequest) {
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() ->
                        new NotFoundException("회원을 찾을 수 없습니다."));

        if (member.getDeletedAt() != null) {
            throw new NotFoundException("회원을 찾을 수 없습니다.");
        }

        if (memberUpdateRequest.email() != null
                && !memberUpdateRequest.email().equals(member.getEmail())
                && memberRepository.existsByEmail(memberUpdateRequest.email())) {
            throw new ConflictException("이미 사용 중인 이메일입니다.");
        }

        String encodedPassword = null;

        if (memberUpdateRequest.password() != null) {
            validateRawPassword(memberUpdateRequest.password());
            encodedPassword =
                    passwordEncoder.encode(memberUpdateRequest.password());
        }

        member.update(
                memberUpdateRequest.email(),
                encodedPassword,
                memberUpdateRequest.nickname(),
                memberUpdateRequest.activityRegion()
        );
        return MemberResponse.from(member);
    }

    @Transactional(readOnly = true)
    public MemberResponse getMember(UUID memberId) {
        Member member = memberRepository.findByIdAndDeletedAtIsNull(memberId)
                .orElseThrow(() -> new NotFoundException("회원을 찾을 수 없습니다."));

        return MemberResponse.from(member);
    }

    @Transactional
    public void deleteMember(UUID memberId) {
        if (memberId == null) {
            throw new IllegalArgumentException("회원ID는 필수입니다.");
        }

        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() ->
                        new NotFoundException("회원을 찾을 수 없습니다."));

        if (member.getDeletedAt() != null) {
            throw new NotFoundException("회원을 찾을 수 없습니다.");
        }

        if(studyRepository.existManagedOngoingStudy(memberId)){
            throw new ConflictException(
                    "관리 중인 스터디가 있습니다. 그룹장 위임 또는 스터디 종료 후 탈퇴해 주세요."
            );
        }
        member.delete(memberId);
    }

    private void validateRawPassword(String password) {
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("비밀번호는 필수입니다.");
        }
    }
}
