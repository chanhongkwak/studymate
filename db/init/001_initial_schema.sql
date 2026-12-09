-- Initial schema for a NEW, EMPTY PostgreSQL 16 database only.
-- Generated from current JPA mappings; reviewed alongside db/manual history.
-- Apply with psql -X -v ON_ERROR_STOP=1 --single-transaction -f this-file.
-- Do not apply historical db/manual scripts after this baseline.

--
-- PostgreSQL database dump
--



SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: public; Type: SCHEMA; Schema: -; Owner: -
--

CREATE SCHEMA IF NOT EXISTS public;


--
-- Name: SCHEMA public; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON SCHEMA public IS 'standard public schema';


SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: branches; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.branches (
    created_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    updated_by uuid NOT NULL,
    name character varying(100) NOT NULL,
    address character varying(255) NOT NULL,
    status character varying(255) NOT NULL,
    CONSTRAINT branches_status_check CHECK (((status)::text = ANY ((ARRAY['ACTIVE'::character varying, 'INACTIVE'::character varying])::text[])))
);


--
-- Name: meeting; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.meeting (
    majority_approved boolean,
    created_at timestamp(6) without time zone NOT NULL,
    end_at timestamp(6) without time zone NOT NULL,
    max_cost_per_person bigint NOT NULL,
    response_closed_at timestamp(6) without time zone,
    response_deadline_at timestamp(6) without time zone,
    start_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    branch_id uuid NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    study_id uuid NOT NULL,
    updated_by uuid NOT NULL,
    status character varying(30) NOT NULL,
    title character varying(100) NOT NULL,
    description character varying(5000),
    cancellation_reason character varying(255),
    CONSTRAINT meeting_cancellation_reason_check CHECK (((cancellation_reason)::text = ANY ((ARRAY['RESERVATION_NOT_CONFIRMED'::character varying, 'LEGACY_PROPOSAL'::character varying])::text[]))),
    CONSTRAINT meeting_status_check CHECK (((status)::text = ANY ((ARRAY['PROPOSED'::character varying, 'CONFIRMED'::character varying, 'CANCELED'::character varying])::text[])))
);


--
-- Name: meeting_participant; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.meeting_participant (
    excluded_at_closure boolean NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    meeting_id uuid NOT NULL,
    member_id uuid NOT NULL,
    study_member_id uuid NOT NULL
);


--
-- Name: meeting_rsvp; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.meeting_rsvp (
    created_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    meeting_id uuid NOT NULL,
    member_id uuid NOT NULL,
    updated_by uuid NOT NULL,
    reason character varying(255),
    status character varying(255) NOT NULL,
    CONSTRAINT meeting_rsvp_status_check CHECK (((status)::text = ANY ((ARRAY['ATTENDING'::character varying, 'NOT_ATTENDING'::character varying])::text[])))
);


--
-- Name: members; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.members (
    activity_region_verified boolean NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    deleted_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid,
    deleted_by uuid,
    id uuid NOT NULL,
    updated_by uuid,
    role character varying(20) NOT NULL,
    status character varying(20) NOT NULL,
    activity_region character varying(50) NOT NULL,
    nickname character varying(50) NOT NULL,
    email character varying(255) NOT NULL,
    password character varying(255) NOT NULL,
    CONSTRAINT members_activity_region_check CHECK (((activity_region)::text = ANY ((ARRAY['SEOUL_GANGNAM'::character varying, 'SEOUL_GANGDONG'::character varying, 'SEOUL_GANGBUK'::character varying, 'SEOUL_GANGSEO'::character varying, 'SEOUL_GWANAK'::character varying, 'SEOUL_GWANGJIN'::character varying, 'SEOUL_GURO'::character varying, 'SEOUL_GEUMCHEON'::character varying, 'SEOUL_NOWON'::character varying, 'SEOUL_DOBONG'::character varying, 'SEOUL_DONGDAEMUN'::character varying, 'SEOUL_DONGJAK'::character varying, 'SEOUL_MAPO'::character varying, 'SEOUL_SEODAEMUN'::character varying, 'SEOUL_SEOCHO'::character varying, 'SEOUL_SEONGDONG'::character varying, 'SEOUL_SEONGBUK'::character varying, 'SEOUL_SONGPA'::character varying, 'SEOUL_YANGCHEON'::character varying, 'SEOUL_YEONGDEUNGPO'::character varying, 'SEOUL_YONGSAN'::character varying, 'SEOUL_EUNPYEONG'::character varying, 'SEOUL_JONGNO'::character varying, 'SEOUL_JUNG'::character varying, 'SEOUL_JUNGNANG'::character varying])::text[]))),
    CONSTRAINT members_role_check CHECK (((role)::text = ANY ((ARRAY['USER'::character varying, 'MASTER'::character varying])::text[]))),
    CONSTRAINT members_status_check CHECK (((status)::text = ANY ((ARRAY['ACTIVE'::character varying, 'SUSPENDED'::character varying, 'DELETED'::character varying])::text[])))
);


--
-- Name: reservation; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.reservation (
    created_at timestamp(6) without time zone NOT NULL,
    end_at timestamp(6) without time zone NOT NULL,
    hourly_rate bigint NOT NULL,
    start_at timestamp(6) without time zone NOT NULL,
    total_amount bigint NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    meeting_id uuid NOT NULL,
    room_id uuid NOT NULL,
    updated_by uuid NOT NULL,
    reservation_status character varying(255) NOT NULL,
    CONSTRAINT reservation_reservation_status_check CHECK (((reservation_status)::text = ANY ((ARRAY['CONFIRMED'::character varying, 'CANCELED'::character varying])::text[])))
);


--
-- Name: reservation_attendance; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.reservation_attendance (
    checked_in_at timestamp(6) without time zone NOT NULL,
    checked_out_at timestamp(6) without time zone,
    id uuid NOT NULL,
    reservation_participant_id uuid NOT NULL
);


--
-- Name: reservation_attendance_grant; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.reservation_attendance_grant (
    expires_at timestamp(6) without time zone NOT NULL,
    issued_at timestamp(6) without time zone NOT NULL,
    used_at timestamp(6) without time zone,
    id uuid NOT NULL,
    reservation_participant_id uuid NOT NULL,
    token_hash character varying(64) NOT NULL,
    action character varying(255) NOT NULL,
    CONSTRAINT reservation_attendance_grant_action_check CHECK (((action)::text = ANY ((ARRAY['CHECK_IN'::character varying, 'CHECK_OUT'::character varying])::text[])))
);


--
-- Name: reservation_participant; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.reservation_participant (
    amount bigint NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    member_id uuid NOT NULL,
    reservation_id uuid NOT NULL
);


--
-- Name: reservation_qr_code; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.reservation_qr_code (
    expired_at timestamp(6) without time zone NOT NULL,
    issued_at timestamp(6) without time zone NOT NULL,
    id uuid NOT NULL,
    issued_by_participant_id uuid NOT NULL,
    reservation_id uuid NOT NULL,
    token_hash character varying(64) NOT NULL
);


--
-- Name: reservation_qr_management; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.reservation_qr_management (
    created_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    delegate_participant_id uuid,
    id uuid NOT NULL,
    operator_participant_id uuid,
    reservation_id uuid NOT NULL,
    updated_by uuid NOT NULL
);


--
-- Name: rooms; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.rooms (
    capacity integer NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    hourly_rate bigint NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    branch_id uuid NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    updated_by uuid NOT NULL,
    name character varying(100) NOT NULL,
    status character varying(255) NOT NULL,
    CONSTRAINT rooms_status_check CHECK (((status)::text = ANY ((ARRAY['ACTIVE'::character varying, 'INACTIVE'::character varying])::text[])))
);


--
-- Name: studies; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.studies (
    max_members integer NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    deleted_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    deleted_by uuid,
    id uuid NOT NULL,
    leader_member_id uuid NOT NULL,
    updated_by uuid NOT NULL,
    status character varying(30) NOT NULL,
    activity_region character varying(50) NOT NULL,
    title character varying(100) NOT NULL,
    description character varying(5000) NOT NULL,
    CONSTRAINT studies_activity_region_check CHECK (((activity_region)::text = ANY ((ARRAY['SEOUL_GANGNAM'::character varying, 'SEOUL_GANGDONG'::character varying, 'SEOUL_GANGBUK'::character varying, 'SEOUL_GANGSEO'::character varying, 'SEOUL_GWANAK'::character varying, 'SEOUL_GWANGJIN'::character varying, 'SEOUL_GURO'::character varying, 'SEOUL_GEUMCHEON'::character varying, 'SEOUL_NOWON'::character varying, 'SEOUL_DOBONG'::character varying, 'SEOUL_DONGDAEMUN'::character varying, 'SEOUL_DONGJAK'::character varying, 'SEOUL_MAPO'::character varying, 'SEOUL_SEODAEMUN'::character varying, 'SEOUL_SEOCHO'::character varying, 'SEOUL_SEONGDONG'::character varying, 'SEOUL_SEONGBUK'::character varying, 'SEOUL_SONGPA'::character varying, 'SEOUL_YANGCHEON'::character varying, 'SEOUL_YEONGDEUNGPO'::character varying, 'SEOUL_YONGSAN'::character varying, 'SEOUL_EUNPYEONG'::character varying, 'SEOUL_JONGNO'::character varying, 'SEOUL_JUNG'::character varying, 'SEOUL_JUNGNANG'::character varying])::text[]))),
    CONSTRAINT studies_status_check CHECK (((status)::text = ANY ((ARRAY['RECRUITING'::character varying, 'RECRUITMENT_CLOSED'::character varying, 'ENDED'::character varying])::text[])))
);


--
-- Name: study_members; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.study_members (
    created_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid NOT NULL,
    id uuid NOT NULL,
    member_id uuid NOT NULL,
    study_id uuid NOT NULL,
    updated_by uuid NOT NULL,
    status character varying(30) NOT NULL,
    application_message character varying(255),
    CONSTRAINT study_members_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING_APPROVAL'::character varying, 'ACTIVE'::character varying, 'REJECTED'::character varying, 'LEFT'::character varying, 'COMPLETE'::character varying, 'CANCELED'::character varying])::text[])))
);


--
-- Name: wallet; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.wallet (
    balance bigint NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    updated_at timestamp(6) without time zone NOT NULL,
    created_by uuid,
    id uuid NOT NULL,
    member_id uuid NOT NULL,
    updated_by uuid
);


--
-- Name: wallet_transaction; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.wallet_transaction (
    amount bigint NOT NULL,
    balance_after bigint NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    created_by uuid,
    id uuid NOT NULL,
    reference_id uuid NOT NULL,
    wallet_id uuid NOT NULL,
    idempotency_key character varying(255) NOT NULL,
    wallet_transaction_type character varying(255) NOT NULL,
    CONSTRAINT wallet_transaction_wallet_transaction_type_check CHECK (((wallet_transaction_type)::text = ANY ((ARRAY['PAYMENT_CHARGE'::character varying, 'RESERVATION_DEBIT'::character varying, 'RESERVATION_RETURN'::character varying])::text[])))
);


--
-- Name: branches branches_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.branches
    ADD CONSTRAINT branches_pkey PRIMARY KEY (id);


--
-- Name: meeting_participant meeting_participant_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.meeting_participant
    ADD CONSTRAINT meeting_participant_pkey PRIMARY KEY (id);


--
-- Name: meeting meeting_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.meeting
    ADD CONSTRAINT meeting_pkey PRIMARY KEY (id);


--
-- Name: meeting_rsvp meeting_rsvp_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.meeting_rsvp
    ADD CONSTRAINT meeting_rsvp_pkey PRIMARY KEY (id);


--
-- Name: members members_email_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.members
    ADD CONSTRAINT members_email_key UNIQUE (email);


--
-- Name: members members_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.members
    ADD CONSTRAINT members_pkey PRIMARY KEY (id);


--
-- Name: reservation_attendance_grant reservation_attendance_grant_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_attendance_grant
    ADD CONSTRAINT reservation_attendance_grant_pkey PRIMARY KEY (id);


--
-- Name: reservation_attendance_grant reservation_attendance_grant_token_hash_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_attendance_grant
    ADD CONSTRAINT reservation_attendance_grant_token_hash_key UNIQUE (token_hash);


--
-- Name: reservation_attendance reservation_attendance_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_attendance
    ADD CONSTRAINT reservation_attendance_pkey PRIMARY KEY (id);


--
-- Name: reservation reservation_meeting_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation
    ADD CONSTRAINT reservation_meeting_id_key UNIQUE (meeting_id);


--
-- Name: reservation_participant reservation_participant_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_participant
    ADD CONSTRAINT reservation_participant_pkey PRIMARY KEY (id);


--
-- Name: reservation reservation_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation
    ADD CONSTRAINT reservation_pkey PRIMARY KEY (id);


--
-- Name: reservation_qr_code reservation_qr_code_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_qr_code
    ADD CONSTRAINT reservation_qr_code_pkey PRIMARY KEY (id);


--
-- Name: reservation_qr_code reservation_qr_code_token_hash_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_qr_code
    ADD CONSTRAINT reservation_qr_code_token_hash_key UNIQUE (token_hash);


--
-- Name: reservation_qr_management reservation_qr_management_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_qr_management
    ADD CONSTRAINT reservation_qr_management_pkey PRIMARY KEY (id);


--
-- Name: reservation_qr_management reservation_qr_management_reservation_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_qr_management
    ADD CONSTRAINT reservation_qr_management_reservation_id_key UNIQUE (reservation_id);


--
-- Name: rooms rooms_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.rooms
    ADD CONSTRAINT rooms_pkey PRIMARY KEY (id);


--
-- Name: studies studies_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.studies
    ADD CONSTRAINT studies_pkey PRIMARY KEY (id);


--
-- Name: study_members study_members_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.study_members
    ADD CONSTRAINT study_members_pkey PRIMARY KEY (id);


--
-- Name: meeting_participant uk_meeting_participant_meeting_member; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.meeting_participant
    ADD CONSTRAINT uk_meeting_participant_meeting_member UNIQUE (meeting_id, member_id);


--
-- Name: meeting_rsvp uk_meeting_rsvp_meeting_member; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.meeting_rsvp
    ADD CONSTRAINT uk_meeting_rsvp_meeting_member UNIQUE (meeting_id, member_id);


--
-- Name: reservation_attendance uk_reservation_attendance_participant; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_attendance
    ADD CONSTRAINT uk_reservation_attendance_participant UNIQUE (reservation_participant_id);


--
-- Name: reservation_participant uk_reservation_participant_reservation_member; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.reservation_participant
    ADD CONSTRAINT uk_reservation_participant_reservation_member UNIQUE (reservation_id, member_id);


--
-- Name: rooms uk_rooms_branch_id_name; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.rooms
    ADD CONSTRAINT uk_rooms_branch_id_name UNIQUE (branch_id, name);


--
-- Name: wallet wallet_member_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.wallet
    ADD CONSTRAINT wallet_member_id_key UNIQUE (member_id);


--
-- Name: wallet wallet_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.wallet
    ADD CONSTRAINT wallet_pkey PRIMARY KEY (id);


--
-- Name: wallet_transaction wallet_transaction_idempotency_key_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.wallet_transaction
    ADD CONSTRAINT wallet_transaction_idempotency_key_key UNIQUE (idempotency_key);


--
-- Name: wallet_transaction wallet_transaction_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.wallet_transaction
    ADD CONSTRAINT wallet_transaction_pkey PRIMARY KEY (id);


--
-- PostgreSQL database dump complete
--


