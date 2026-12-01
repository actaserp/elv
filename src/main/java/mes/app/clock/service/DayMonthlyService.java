package mes.app.clock.service;

import lombok.extern.slf4j.Slf4j;
import mes.app.common.TenantContext;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class DayMonthlyService {

    @Autowired
    SqlRunner sqlRunner;

    @Autowired
    @Qualifier("mainSqlRunner")
    SqlRunner mainSqlRunner;   // 본사 DB (auth_user.is_active 기준 활성여부 판단용)

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private NamedParameterJdbcTemplate namedJdbc;

    // =========================================================
    // 본사 DB(auth_user)에서 비활성(is_active=false) 사용자의 personid 목록 조회
    //   - is_active 의 실제 값은 본사 DB에만 정확히 반영됨(사업체 DB 복제본은 미동기화)
    //   - 사업체 DB 근태 조회에서 이 personid 들을 제외하기 위함
    // =========================================================
    private List<Integer> getInactivePersonIds(String spjangcd) {
        // 본사 auth_user 는 사업체를 db_key(ZQ/IX/GO/AN/DJ) 로 구분한다.
        // spjangcd 는 전 사업체가 'ZZ' 라 그걸로 거르면 타 사업체의 비활성 personid 까지 딸려오고,
        // person.id 가 사업체별 자동증가 PK 라 값이 겹치면 엉뚱한 사람이 근태 화면에서 빠진다.
        // 화면이 넘겨주는 spjangcd 로는 구분이 안 되므로 TenantContext 에서 db_key 를 가져온다.
        String dbKey = TenantContext.getDbKey();
        if (dbKey == null || dbKey.isBlank()) {
            log.warn("getInactivePersonIds - db_key 를 알 수 없어 활성필터 미적용");
            return java.util.Collections.emptyList();
        }

        MapSqlParameterSource p = new MapSqlParameterSource();
        p.addValue("dbKey", dbKey);
        String sql = """
                SELECT personid
                FROM auth_user
                WHERE is_active = false
                  AND personid IS NOT NULL
                  AND db_key = :dbKey
                """;
        try {
            List<Map<String, Object>> rows = this.mainSqlRunner.getRows(sql, p);
            return rows.stream()
                    .map(r -> r.get("personid"))
                    .filter(java.util.Objects::nonNull)
                    .map(v -> ((Number) v).intValue())
                    .toList();
        } catch (Exception e) {
            log.warn("getInactivePersonIds 조회 실패 - 활성필터 미적용: {}", e.getMessage());
            return java.util.Collections.emptyList();
        }
    }

    // =========================================================
    // 일별 근태 목록 조회
    // =========================================================
    public List<Map<String, Object>> getDayList(String work_division, String serchday, String spjangcd, String depart,
                                                String officecd, String startday, String endday, String personCode) {
        MapSqlParameterSource paramMap = new MapSqlParameterSource();

        String workym = null;
        String workday = null;
        if (serchday != null && serchday.length() == 8) {
            workym  = serchday.substring(0, 6);
            workday = serchday.substring(6, 8);
        }

        /* 기간 조회 모드 — 사원 한 명과 시작·종료일자를 함께 넘겼을 때만 켠다.

           하루 조회는 person 을 기준에 두고 tb_pb201 을 LEFT JOIN 한다. 그래야 그 날
           출근을 찍지 않은 사람도 빈 행으로 남아 "오늘 누가 안 찍었나" 가 보인다.
           기간 조회를 그 기준으로 하면 사원수 × 날짜수 만큼 빈 행이 생긴다
           (주원 52명 × 10개월 = 15,000행). 그래서 기간 모드는 기준을 tb_pb201 로
           뒤집고 person 을 INNER JOIN 한다 — 기록이 있는 날만 나온다.

           사원 지정을 필수로 둔 것도 같은 이유다. 한 명이면 최대 365행이다.

           사원은 person.Code('p'+사번)로 받는다. 화면이 사원검색 팝업
           (/api/system/user/getPerson)을 쓰는데, 그 팝업은 tb_xusers·tb_ja001 기준이라
           person.id 를 모르고 사번만 준다. person.Code 가 그 사번과 맞물리는 유일한 칸이다.
           (tb_pb201.perid 에는 person.id 숫자가 들어간다 — 사번이 아니다.)
           2026-11-26 주원 요청(일정기간 직원별 근태 일괄조회)으로 추가. */
        String perCode = personCode != null ? personCode.trim() : "";
        boolean isRange = !perCode.isEmpty()
                && startday != null && startday.length() == 8
                && endday   != null && endday.length()   == 8;

        paramMap.addValue("work_division", work_division != null ? work_division : "");
        paramMap.addValue("depart_id",     depart        != null ? depart        : "");
        paramMap.addValue("officecd",      officecd      != null ? officecd.trim() : "");
        paramMap.addValue("workym",  workym);
        paramMap.addValue("workday", workday);
        paramMap.addValue("spjangcd", spjangcd);
        paramMap.addValue("startday",  startday);
        paramMap.addValue("endday",    endday);
        paramMap.addValue("person_code", perCode);

        // 본사 DB 기준 비활성 사용자 personid (사업체 DB에서 제외)
        List<Integer> inactiveIds = getInactivePersonIds(spjangcd);
        boolean hasInactive = inactiveIds != null && !inactiveIds.isEmpty();
        paramMap.addValue("inactiveIds", hasInactive ? inactiveIds : java.util.List.of(-1));

        // 기준 테이블 — 하루는 person, 기간은 tb_pb201 이 기준이다. 위 주석 참고.
        String fromClause = isRange ? """
                    FROM tb_pb201 t
                    INNER JOIN person p
                        ON p.id = t.perid
                        AND p.spjangcd = t.spjangcd
                """ : """
                    FROM person p
                    LEFT JOIN tb_pb201 t
                        ON t.perid = p.id
                        AND t.workym = :workym
                        AND t.workday = :workday
                """;

        /* workday 가 한 자리로 들어온 행이 있어 비교 전에 0 을 채운다.
           SELECT 절의 workymd 도 같은 처리를 한다. */
        String rangeWhere = isRange ? """
                    AND CONCAT(t.workym, RIGHT('0' + t.workday, 2)) BETWEEN :startday AND :endday
                    AND p.Code = :person_code
                """ : "";

        // 하루 조회는 기존처럼 DB 반환 순서를 그대로 둔다(화면이 사원명 기준으로 읽는다).
        String orderBy = isRange ? " ORDER BY t.workym, t.workday, t.idx " : "";

        String sql = """
                SELECT 
                        ROW_NUMBER() OVER (ORDER BY p.Name) AS row_num,
                        t.workym,
                        t.workday,
                        SUBSTRING(t.workym, 1, 4) + '-' + SUBSTRING(t.workym, 5, 2) + '-' + RIGHT('0' + t.workday, 2) AS workymd,
                        p.id,
                        /* idx 를 내려주지 않아 화면이 행을 구분하지 못했다.
                           저장은 전부 idx=1 로 가서 추가근무를 고치면 일반근무가 덮어써졌고,
                           삭제는 그 날짜·사원의 행을 통째로 지웠다. 2026-11-09 정정 */
                        t.idx,
                        t.worknum,
                        t.holiyn,
                        t.workyn,
                        t.workcd,
                        t.starttime,
                        t.endtime,
                        t.worktime,
                        t.nomaltime,
                        t.overtime,
                        t.nighttime,
                        t.holitime,
                        t.jitime,
                        t.jotime,
                        t.yuntime,
                        t.abtime,
                        t.bantime,
                        t.remark,
                        t.out_remark,
                        t.mid_remark,
                        t.fixflag,
                        t.address,
                        t.latitude,
                        t.longitude,
                        t.out_address,
                        t.out_latitude,
                        t.out_longitude,
                        t.latitude,
                        t.longitude,
                        t.out_address,
                        t.out_latitude,
                        t.out_longitude,
                        t.mid_time,
                        t.mid_address,
                        t.mid_latitude,
                        t.mid_longitude,
                        g.Value AS group_name,
                        s.Value as jik_id,
                        tp210.worknm as worknm,
                        p.Name as first_name,
                        au.username as username,
                        pz.RSPNM,
                        t.spjangcd as spjangcd
                """
                + fromClause
                + """
                    LEFT JOIN (
                        SELECT Code, Value
                        FROM sys_code
                        WHERE CodeType = 'work_division'
                    ) g ON g.Code = RIGHT('0' + CAST(p.PersonGroup_id AS VARCHAR), 2)
                    LEFT JOIN (
                        SELECT Code, Value
                        FROM sys_code
                        WHERE CodeType = 'jik_type'
                    ) s ON s.Code = p.jik_id
                    LEFT JOIN tb_pb210 tp210 ON tp210.workcd = t.workcd
                    LEFT JOIN auth_user au ON au.personid = p.id
                    LEFT JOIN tb_ja001 j  ON j.perid = CONCAT('p', au.username) AND j.spjangcd = p.spjangcd
                    LEFT JOIN tb_jc002 jc ON j.divicd = jc.divicd
                    LEFT JOIN tb_pz001 pz  ON j.rspcd = pz.[RSPCD]
                    WHERE (
                        :work_division = '' OR
                        RIGHT('0' + CAST(p.PersonGroup_id AS VARCHAR), 2) = :work_division
                    )
                    AND (
                        :depart_id = ''
                        OR jc.divicd = :depart_id
                    )
                    -- 팀(TB_PZ012.officecd). 사원의 소속팀은 TB_JA001.officecd 에만 있다.
                    -- char(2) vs char(3) 이라 공백 패딩을 걷어내고 비교한다.
                    AND (
                        :officecd = ''
                        OR LTRIM(RTRIM(ISNULL(j.officecd, ''))) = :officecd
                    )
                    AND p.spjangcd = :spjangcd
                    AND p.id NOT IN (:inactiveIds)
                """
                + rangeWhere
                + orderBy;

        long start = System.currentTimeMillis();
        List<Map<String, Object>> result = this.sqlRunner.getRows(sql, paramMap);
        long end = System.currentTimeMillis();
        log.info("getDayList 쿼리 실행시간: {}ms / spjangcd={}, range={}, workym={}, workday={}, {}~{}, code={}",
                (end - start), spjangcd, isRange, workym, workday, startday, endday, perCode);

        return result;
    }

    // =========================================================
    // 근태구분 목록 조회
    // =========================================================
    public List<Map<String, String>> workcdList(String spjangcd) {
        MapSqlParameterSource dicParam = new MapSqlParameterSource();
        dicParam.addValue("spjangcd", spjangcd);

        String sql = """
                SELECT worknm, workcd
                FROM tb_pb210
                WHERE spjangcd = :spjangcd
            """;

        List<Map<String, Object>> rows = this.sqlRunner.getRows(sql, dicParam);
        return rows.stream()
                .map(row -> {
                    Map<String, String> map = new HashMap<>();
                    map.put("worknm", (String) row.get("worknm"));
                    map.put("workcd", (String) row.get("workcd"));
                    return map;
                })
                .toList();
    }

    // =========================================================
    // 일별 근태 저장 (savedata) - UPSERT
    // =========================================================
    @Transactional
    public int saveDayData(Map<String, Object> item, String spjangcd) {
        String workymd = (String) item.get("workymd");
        String workym  = workymd.substring(0, 4) + workymd.substring(5, 7);
        String workday = workymd.substring(8, 10);

        String perid = String.valueOf(((Number) item.get("id")).intValue());

        /* 추가등록(화면 「추가등록」 버튼)으로 만든 행은 idx 를 서버가 정한다.
           같은 날짜·사원의 max + 1 이다. 화면이 정하면 두 사람이 동시에 등록할 때
           같은 번호가 되어 서로 덮어쓴다. 추가근무는 idx 2 이상으로 쌓인다. */
        int idx;
        if (Boolean.TRUE.equals(item.get("__isNew"))) {
            Integer maxIdx = jdbcTemplate.queryForObject("""
                    SELECT ISNULL(MAX(idx), 0) FROM tb_pb201
                    WHERE spjangcd = ? AND workym = ? AND workday = ? AND perid = ?
                    """, Integer.class, spjangcd, workym, workday, perid);
            idx = (maxIdx == null ? 0 : maxIdx) + 1;
        } else {
            idx = item.get("idx") != null ? ((Number) item.get("idx")).intValue() : 1;
        }

        String workcd     = (String) item.get("workcd");
        String starttime  = nullIfBlank((String) item.get("starttime"));
        String endtime    = nullIfBlank((String) item.get("endtime"));
        String address    = nullIfBlank((String) item.get("address"));
        String outAddress = nullIfBlank((String) item.get("out_address"));
        /* 중간보고(mid_time·mid_address·mid_remark)는 2026-11-26 부터 여기서 저장하지 않는다.
           중간보고 탭이 따로 생겨 일별 화면에서 칸을 뺐고, 칸이 없으면 화면이 값을 안 보내
           NULL 로 덮어쓰게 된다. 동방에서 모바일로 찍은 16건이 그렇게 사라진 것으로 보인다
           (로그는 저장 성공 + verify OK 인데 tb_pb201 에는 0건).
           이제 mid_* 는 모바일만 쓴다 — tb_pb201 에 마지막 기록, tb_pb211 에 이력. */

        BigDecimal nomaltime = toBigDecimal(item.get("nomaltime"));
        BigDecimal overtime  = toBigDecimal(item.get("overtime"));
        BigDecimal nighttime = toBigDecimal(item.get("nighttime"));
        BigDecimal holitime  = toBigDecimal(item.get("holitime"));
        BigDecimal worktime  = toBigDecimal(item.get("worktime"));
        // 지각·휴가·결근은 DB 가 numeric(5,2) 다. Integer 로 읽으면 반차(0.5) 입력이
        // NumberFormatException 으로 떨어져 조용히 NULL 로 저장됐다.
        BigDecimal jitime    = toBigDecimal(item.get("jitime"));
        BigDecimal yuntime   = toBigDecimal(item.get("yuntime"));
        BigDecimal abtime    = toBigDecimal(item.get("abtime"));

        // 비고 — 출근/퇴근. 빈 칸으로 지우면 NULL 로 돌린다 (중간보고 비고는 위 주석 참고)
        String remark    = nullIfBlank((String) item.get("remark"));
        String outRemark = nullIfBlank((String) item.get("out_remark"));

        // 존재 여부 확인
        String checkSql = """
                SELECT COUNT(*) FROM tb_pb201
                WHERE spjangcd = ? AND workym = ? AND workday = ? AND perid = ? AND idx = ?
                """;
        int count = jdbcTemplate.queryForObject(checkSql, Integer.class, spjangcd, workym, workday, perid, idx);

        if (count > 0) {
            // UPDATE
            String updateSql = """
                    UPDATE tb_pb201
                    SET workcd      = ?,
                        starttime   = ?,
                        endtime     = ?,
                        nomaltime   = ?,
                        jitime      = ?,
                        overtime    = ?,
                        nighttime   = ?,
                        yuntime     = ?,
                        abtime      = ?,
                        holitime    = ?,
                        worktime    = ?,
                        address     = ?,
                        out_address = ?,
                        remark      = ?,
                        out_remark  = ?,
                        /* 위치를 빈 칸으로 지우면 좌표도 함께 지운다.
                           좌표만 남으면 주소는 비었는데 지도에는 마커가 계속 떠서,
                           화면에서 지웠다고 생각한 위치가 지도에 그대로 보인다.
                           주소를 고치기만 한 경우(값이 있는 경우)에는 좌표를 건드리지 않는다 —
                           관리자가 주소 문구만 다듬는 일이 많고, 그때 좌표를 잃으면 안 된다.
                           mid_latitude·mid_longitude 는 뺐다 — 중간보고는 여기서 안 고친다. */
                        latitude      = CASE WHEN ? IS NULL THEN NULL ELSE latitude      END,
                        longitude     = CASE WHEN ? IS NULL THEN NULL ELSE longitude     END,
                        out_latitude  = CASE WHEN ? IS NULL THEN NULL ELSE out_latitude  END,
                        out_longitude = CASE WHEN ? IS NULL THEN NULL ELSE out_longitude END
                    WHERE spjangcd = ? AND workym = ? AND workday = ? AND perid = ? AND idx = ?
                    """;
            return jdbcTemplate.update(updateSql,
                    workcd, starttime, endtime,
                    nomaltime, jitime, overtime, nighttime, yuntime, abtime, holitime, worktime,
                    address, outAddress, remark, outRemark,
                    address, address, outAddress, outAddress,
                    spjangcd, workym, workday, perid, idx);
        } else {
            // INSERT
            String insertSql = """
                    INSERT INTO tb_pb201
                        (spjangcd, workym, workday, perid, idx, fixflag,
                         workcd, starttime, endtime,
                         nomaltime, jitime, overtime, nighttime, yuntime, abtime, holitime, worktime,
                         address, out_address, remark, out_remark)
                    VALUES (?, ?, ?, ?, ?, '0', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            return jdbcTemplate.update(insertSql,
                    spjangcd, workym, workday, perid, idx,
                    workcd, starttime, endtime,
                    nomaltime, jitime, overtime, nighttime, yuntime, abtime, holitime, worktime,
                    address, outAddress, remark, outRemark);
        }
    }

    // =========================================================
    // 일별 근태 수정 저장 (save - 마감 처리용)
    // =========================================================
    @Transactional
    public int saveDayMagam(Map<String, Object> item, String spjangcd) {
        String workym  = (String) item.get("workym");
        String workday = (String) item.get("workday");
        String perid   = String.valueOf(((Number) item.get("id")).intValue());
        int    idx     = item.get("idx") != null ? ((Number) item.get("idx")).intValue() : 1;

        String workcd     = (String) item.get("workcd");
        String starttime  = nullIfBlank((String) item.get("starttime"));
        String endtime    = nullIfBlank((String) item.get("endtime"));
        String address    = nullIfBlank((String) item.get("address"));
        String outAddress = nullIfBlank((String) item.get("out_address"));
        // 중간보고는 마감에서도 건드리지 않는다 — saveDayData 의 주석 참고.

        BigDecimal nomaltime = toBigDecimal(item.get("nomaltime"));
        BigDecimal overtime  = toBigDecimal(item.get("overtime"));
        BigDecimal nighttime = toBigDecimal(item.get("nighttime"));
        BigDecimal holitime  = toBigDecimal(item.get("holitime"));
        BigDecimal worktime  = toBigDecimal(item.get("worktime"));
        // 지각·휴가·결근은 DB 가 numeric(5,2) 다. Integer 로 읽으면 반차(0.5) 입력이
        // NumberFormatException 으로 떨어져 조용히 NULL 로 저장됐다.
        BigDecimal jitime    = toBigDecimal(item.get("jitime"));
        BigDecimal yuntime   = toBigDecimal(item.get("yuntime"));
        BigDecimal abtime    = toBigDecimal(item.get("abtime"));

        String sql = """
                UPDATE tb_pb201
                SET fixflag     = '1',
                    workcd      = ?,
                    starttime   = ?,
                    endtime     = ?,
                    nomaltime   = ?,
                    jitime      = ?,
                    overtime    = ?,
                    nighttime   = ?,
                    yuntime     = ?,
                    abtime      = ?,
                    holitime    = ?,
                    worktime    = ?,
                    address     = ?,
                    out_address = ?,
                    /* 위치를 지우면 좌표도 지운다 — 저장(savedata) 과 같은 규칙 */
                    latitude      = CASE WHEN ? IS NULL THEN NULL ELSE latitude      END,
                    longitude     = CASE WHEN ? IS NULL THEN NULL ELSE longitude     END,
                    out_latitude  = CASE WHEN ? IS NULL THEN NULL ELSE out_latitude  END,
                    out_longitude = CASE WHEN ? IS NULL THEN NULL ELSE out_longitude END
                WHERE spjangcd = ? AND workym = ? AND workday = ? AND perid = ? AND idx = ?
                """;
        return jdbcTemplate.update(sql,
                workcd, starttime, endtime,
                nomaltime, jitime, overtime, nighttime, yuntime, abtime, holitime, worktime,
                address, outAddress,
                address, address, outAddress, outAddress,
                spjangcd, workym, workday, perid, idx);
    }

    // =========================================================
    // 일별 마감 취소 - 해당 날짜 전체 idx fixflag=0
    // =========================================================
    @Transactional
    public int cancelDayMagam(String spjangcd, String perid, String workym, String workday) {
        String sql = """
                UPDATE tb_pb201
                SET fixflag = '0'
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ?
                """;
        return jdbcTemplate.update(sql, spjangcd, perid, workym, workday);
    }

    // =========================================================
    // 일별 근태 삭제 (미마감 레코드만)
    // =========================================================
    @Transactional
    /**
     * 선택한 근무 1건을 지운다.
     *
     * <b>idx 를 반드시 받는다.</b> 예전에는 조건에 없어서 그 사원·그 날짜의 미마감 행을
     * 전부 지웠다 — 추가근무(idx 2 이상)를 지우려 하면 일반근무까지 함께 사라졌다.
     * 2026-11-09 동방에서 실제로 발생했다.
     */
    public int deleteDayData(String spjangcd, String perid, String workym, String workday, int idx) {
        String sql = """
                DELETE FROM tb_pb201
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ? AND idx = ?
                  AND (fixflag = '0' OR fixflag IS NULL)
                """;
        return jdbcTemplate.update(sql, spjangcd, perid, workym, workday, idx);
    }

    // =========================================================
    // 월정산 목록 조회
    // =========================================================
    public List<Map<String, Object>> getMonthlyReadList(String person_name, String startdate, String spjangcd, String depart,
                                                        String officecd) {
        MapSqlParameterSource paramMap = new MapSqlParameterSource();
        paramMap.addValue("person_name", person_name != null ? person_name : "");
        paramMap.addValue("depart_id",   depart      != null ? depart      : "");
        paramMap.addValue("officecd",    officecd    != null ? officecd.trim() : "");
        paramMap.addValue("startdate",   startdate);
        paramMap.addValue("spjangcd",    spjangcd);

        // 본사 DB 기준 비활성 사용자 personid (사업체 DB에서 제외)
        List<Integer> inactiveIds = getInactivePersonIds(spjangcd);
        boolean hasInactive = inactiveIds != null && !inactiveIds.isEmpty();
        paramMap.addValue("inactiveIds", hasInactive ? inactiveIds : java.util.List.of(-1));

        String sql = """
            SELECT
                t.workym,
                t.personid,
                t.workday,
                t.worktime,
                t.nomaltime,
                t.overtime,
                t.nighttime,
                t.holitime,
                t.jitime,
                t.jotime,
                t.yuntime,
                t.abtime,
                t.bantime,
                t.fixflag,
                s.Value as jik_id,
                p.Name as first_name,
                pz.RSPNM,
                t.spjangcd as spjangcd
            FROM tb_pb203 t
            LEFT JOIN person p ON p.id = t.personid
            LEFT JOIN (
                SELECT Code, Value
                FROM sys_code
                WHERE CodeType = 'jik_type'
            ) s ON s.Code = p.jik_id
            LEFT JOIN auth_user au ON au.personid = p.id
            LEFT JOIN tb_ja001 j  ON j.perid = CONCAT('p', au.username) AND j.spjangcd = p.spjangcd
            LEFT JOIN tb_jc002 jc ON j.divicd = jc.divicd
            LEFT JOIN tb_pz001 pz  ON j.rspcd = pz.RSPCD
            WHERE
                (:person_name = '' OR CAST(t.personid AS VARCHAR) = :person_name)
                AND (:depart_id = '' OR jc.divicd = :depart_id)
                -- 팀(TB_PZ012.officecd) — getDayList 와 동일한 조건
                AND (:officecd = '' OR LTRIM(RTRIM(ISNULL(j.officecd, ''))) = :officecd)
                AND t.spjangcd = :spjangcd
                AND t.workym = :startdate
                AND p.id NOT IN (:inactiveIds)
        """;

        return this.sqlRunner.getRows(sql, paramMap);
    }

    // =========================================================
    // 월정산 실행 (재정산 가능)
    //   - 이미 월마감(fixflag='1')된 인원이 한 명이라도 있으면 중단
    //     → 월 마감 취소 후 재정산하도록 안내
    //   - 미마감(fixflag='0') 행만 삭제 후 재집계하므로 중복 누적 없음
    //   반환: { fixedCount : 월마감 인원수, insertCount : 재집계 건수 }
    // =========================================================
    @Transactional
    public Map<String, Object> insertWorkSummary(String spjangcd, String workym) {
        Map<String, Object> ret = new HashMap<>();

        // 1) 월마감 인원 확인
        String fixedSql = """
                SELECT COUNT(*) FROM tb_pb203
                WHERE spjangcd = ? AND workym = ? AND fixflag = '1'
                """;
        int fixedCount = jdbcTemplate.queryForObject(fixedSql, Integer.class, spjangcd, workym);

        if (fixedCount > 0) {
            ret.put("fixedCount",  fixedCount);
            ret.put("insertCount", 0);
            return ret;   // 재정산 중단
        }

        // 2) 미마감 행 삭제 (재정산 시 중복 방지)
        String deleteSql = """
                DELETE FROM tb_pb203
                WHERE spjangcd = ? AND workym = ?
                  AND (fixflag = '0' OR fixflag IS NULL)
                """;
        jdbcTemplate.update(deleteSql, spjangcd, workym);

        // 3) 일별 마감(fixflag='1') 데이터로 재집계
        String insertSql = """
                INSERT INTO tb_pb203 (
                    workym, workday, personid, fixflag,
                    worktime, nomaltime, overtime, nighttime, holitime,
                    jitime, jotime, yuntime, abtime, bantime, spjangcd
                )
                SELECT
                    ? AS workym,
                    COUNT(DISTINCT t.workday) AS workday,
                    t.perid,
                    '0' AS fixflag,
                    SUM(t.worktime),
                    SUM(t.nomaltime),
                    SUM(t.overtime),
                    SUM(t.nighttime),
                    SUM(t.holitime),
                    SUM(t.jitime),
                    SUM(t.jotime),
                    SUM(t.yuntime),
                    SUM(t.abtime),
                    SUM(t.bantime),
                    t.spjangcd
                FROM tb_pb201 t
                WHERE t.spjangcd = ?
                  AND t.workym = ?
                  AND t.fixflag = '1'
                GROUP BY t.perid, t.workym, t.spjangcd
                """;
        int insertCount = jdbcTemplate.update(insertSql, workym, spjangcd, workym);

        ret.put("fixedCount",  0);
        ret.put("insertCount", insertCount);
        return ret;
    }

    // =========================================================
    // 월정산 마감 저장
    // =========================================================
    @Transactional
    public int saveMonthlyMagam(Map<String, Object> item) {
        String     workym    = (String) item.get("workym");
        String     spjangcd  = (String) item.get("spjangcd");
        int        personid  = ((Number) item.get("personid")).intValue();

        BigDecimal nomaltime = toBigDecimal(item.get("nomaltime"));
        BigDecimal worktime  = toBigDecimal(item.get("worktime"));
        BigDecimal jitime    = toBigDecimal(item.get("jitime"));
        BigDecimal jotime    = toBigDecimal(item.get("jotime"));
        BigDecimal overtime  = toBigDecimal(item.get("overtime"));
        BigDecimal nighttime = toBigDecimal(item.get("nighttime"));
        BigDecimal yuntime   = toBigDecimal(item.get("yuntime"));
        BigDecimal abtime    = toBigDecimal(item.get("abtime"));
        BigDecimal holitime  = toBigDecimal(item.get("holitime"));
        Integer    workday   = toInteger(item.get("workday"));

        String sql = """
                UPDATE tb_pb203
                SET fixflag   = '1',
                    workday   = ?,
                    nomaltime = ?,
                    worktime  = ?,
                    jitime    = ?,
                    jotime    = ?,
                    overtime  = ?,
                    nighttime = ?,
                    yuntime   = ?,
                    abtime    = ?,
                    holitime  = ?
                WHERE spjangcd = ? AND workym = ? AND personid = ?
                """;
        return jdbcTemplate.update(sql,
                workday, nomaltime, worktime, jitime, jotime,
                overtime, nighttime, yuntime, abtime, holitime,
                spjangcd, workym, personid);
    }

    // =========================================================
    // 월정산 삭제
    // =========================================================
    @Transactional
    public int deleteMonthly(String spjangcd, String workym, int personid) {
        String sql = "DELETE FROM tb_pb203 WHERE spjangcd = ? AND workym = ? AND personid = ?";
        return jdbcTemplate.update(sql, spjangcd, workym, personid);
    }

    // =========================================================
    // 월정산 마감 취소
    // =========================================================
    @Transactional
    public int cancelMonthlyMagam(String spjangcd, String workym, int personid) {
        String sql = "UPDATE tb_pb203 SET fixflag = '0' WHERE spjangcd = ? AND workym = ? AND personid = ?";
        return jdbcTemplate.update(sql, spjangcd, workym, personid);
    }

    // =========================================================
    // 팀 목록 조회 (TB_PZ012)
    //   ACTAS 마스터는 한 테이블에 여러 회사가 섞이는 구조라 custcd 를 반드시 건다.
    //   (실제로 일부 사업체 DB의 TB_PZ012 에 타 회사 행이 남아 있었다)
    // =========================================================
    public List<Map<String, Object>> getTeamList(String spjangcd) {
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);

        Map<String, Object> row = this.sqlRunner.getRow(
                "SELECT custcd FROM tb_xa012 WHERE spjangcd = :spjangcd", param);
        if (row == null || row.get("custcd") == null) return List.of();
        param.addValue("custcd", String.valueOf(row.get("custcd")).trim());

        String sql = """
                    SELECT
                        LTRIM(RTRIM(officecd)) as value,
                        officenm              as text
                    FROM TB_PZ012 WITH(NOLOCK)
                    WHERE custcd   = :custcd
                      AND spjangcd = :spjangcd
                      AND useyn    = '1'
                    ORDER BY officecd
                """;
        return this.sqlRunner.getRows(sql, param);
    }

    // =========================================================
    // 부서 목록 조회
    // =========================================================
    public List<Map<String, Object>> getDepartList(String spjangcd) {
        String sql = """
                    SELECT
                        divicd as value,
                        divinm as text
                    FROM tb_jc002
                    WHERE spjangcd = :spjangcd
                    ORDER BY divinm
                """;
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);
        return sqlRunner.getRows(sql, param);
    }

    // =========================================================
    // 중간보고 이력 조회 (tb_pb211)
    //
    //  2026-11-26 주원 요청 — "중간보고를 일/월별근태현황에서 분리해 직원별·시간별로
    //  기록·조회". tb_pb201.mid_* 는 마지막 한 건만 남아서 하루에 여러 번 보고하면
    //  앞의 것이 사라진다. 이력은 tb_pb211 에 누를 때마다 한 행씩 쌓인다.
    //
    //  사원 지정은 선택이다. 기간조회 탭과 달리 행이 많지 않아(한 사업체가 한 달에
    //  수십 건) 기간만으로 전체를 봐도 된다. 사원을 고르면 그 사람만 거른다.
    // =========================================================
    public List<Map<String, Object>> getMidReportList(String spjangcd, String startday,
                                                      String endday, String personCode) {
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);
        param.addValue("startday", startday);
        param.addValue("endday", endday);
        param.addValue("person_code", personCode != null ? personCode.trim() : "");

        String sql = """
                SELECT
                    SUBSTRING(h.workym, 1, 4) + '-' + SUBSTRING(h.workym, 5, 2)
                        + '-' + RIGHT('0' + h.workday, 2)        AS workymd,
                    h.workym,
                    h.workday,
                    h.perid,
                    h.idx,
                    h.seq,
                    h.reptime,
                    h.inflag,
                    /* 사내 근무는 좌표·주소를 남기지 않는다(출퇴근과 같은 규칙).
                       화면에서 빈 칸으로 두는 대신 무엇인지 알 수 있게 표시한다. */
                    CASE WHEN h.inflag = '0' THEN '사내' ELSE '외부' END AS inflag_nm,
                    h.address,
                    h.latitude,
                    h.longitude,
                    h.remark,
                    /* 날짜는 서버가 문자열로 포맷해 내린다 — 화면에서 Date 객체를
                       다루면 그리드 표시와 엑셀 다운로드가 서로 달라진다. */
                    CONVERT(varchar(19), h.regdate, 120) AS regdate,
                    p.Name      AS first_name,
                    p.Code      AS person_code,
                    au.username AS username,
                    pz.RSPNM
                FROM tb_pb211 h
                INNER JOIN person p
                    ON p.id = h.perid
                   AND p.spjangcd = h.spjangcd
                LEFT JOIN auth_user au ON au.personid = p.id
                LEFT JOIN tb_ja001 j   ON j.perid = p.Code AND j.spjangcd = p.spjangcd
                LEFT JOIN tb_pz001 pz  ON j.rspcd = pz.[RSPCD]
                WHERE h.spjangcd = :spjangcd
                  AND CONCAT(h.workym, RIGHT('0' + h.workday, 2)) BETWEEN :startday AND :endday
                  AND (:person_code = '' OR p.Code = :person_code)
                ORDER BY h.workym, h.workday, h.reptime, h.seq
                """;

        return sqlRunner.getRows(sql, param);
    }

    // =========================================================
    // 유틸 메서드
    // =========================================================
    private String nullIfBlank(String s) {
        return (s != null && !s.trim().isEmpty()) ? s.trim() : null;
    }

    private BigDecimal toBigDecimal(Object val) {
        if (val == null) return null;
        try { return new BigDecimal(val.toString()); } catch (NumberFormatException e) { return null; }
    }

    private Integer toInteger(Object val) {
        if (val == null) return null;
        try { return Integer.parseInt(val.toString()); } catch (NumberFormatException e) { return null; }
    }
}
