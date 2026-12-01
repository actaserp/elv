package mes.app.mobile.Service;

import lombok.extern.slf4j.Slf4j;
import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
public class MobileMainService {

    @Autowired
    SqlRunner sqlRunner;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    // =========================================================
    // 사용자 기본 정보 조회
    // =========================================================
    public Map<String, Object> getUserInfo(String username) {
        MapSqlParameterSource dicParam = new MapSqlParameterSource();
        dicParam.addValue("username", username);

        String sql = """
                SELECT TOP 1
                    a.first_name,
                    a.last_name,
                    jc.divinm,
                    t.starttime,
                    d.[Name],
                    s.[Value] as jik_id,
                    a.personid,
                    pz.RSPNM
                FROM auth_user a
                LEFT JOIN tb_pb201 t
                    ON  t.perid    = a.personid
                    AND t.idx      = 1
                    AND FORMAT(GETDATE(), 'dd')     = t.workday
                    AND FORMAT(GETDATE(), 'yyyyMM') = t.workym
                LEFT JOIN person p
                    ON p.id = a.personid
                LEFT JOIN depart d
                    ON p.Depart_id = d.id
                LEFT JOIN (
                    SELECT Code, Value
                    FROM sys_code
                    WHERE CodeType = 'jik_type' 
                ) s ON s.Code = p.jik_id
                LEFT JOIN tb_xusers u
                    ON  u.perid   = a.username
                    AND a.last_name = u.pernm
                LEFT JOIN tb_ja001 j  ON j.perid  = CONCAT('p', u.perid)
                LEFT JOIN tb_jc002 jc ON j.divicd = jc.divicd
                LEFT JOIN tb_pz001 pz ON j.rspcd  = pz.RSPCD
                WHERE a.username = :username
                ORDER BY t.starttime DESC;
                """;

        return this.sqlRunner.getRow(sql, dicParam);
    }

    // =========================================================
    // 근태설정 조회 (근무구분별 출퇴근 기준시간)
    // =========================================================
    public Map<String, Object> getWorkTime(String workType) {
        MapSqlParameterSource dicParam = new MapSqlParameterSource();
        dicParam.addValue("workType", workType);

        String sql = """
                SELECT sttime,
                       endtime,
                       ovsttime,
                       ovedtime,
                       ngsttime,
                       ngedtime
                FROM tb_pbcont
                WHERE flag = :workType
                """;

        return this.sqlRunner.getRow(sql, dicParam);
    }

    // =========================================================
    // 일반 출근시간 조회 (idx=1)
    // =========================================================
    public Map<String, Object> getInOfficeTime(String username, String spjangcd) {
        MapSqlParameterSource dicParam = new MapSqlParameterSource();
        dicParam.addValue("username", username);
        dicParam.addValue("spjangcd", spjangcd);

        String sql = """
                SELECT t.starttime,
                       t.endtime,
                       t.workcd,
                       t.remark,
                       t.mid_time
                FROM auth_user a
                LEFT JOIN tb_pb201 t
                    ON  t.perid    = a.personid
                    AND t.spjangcd = :spjangcd
                    AND t.idx      = 1
                    AND FORMAT(GETDATE(), 'dd')     = t.workday
                    AND FORMAT(GETDATE(), 'yyyyMM') = t.workym
                WHERE a.username = :username
                """;

        return this.sqlRunner.getRow(sql, dicParam);
    }

    // =========================================================
    // 추가근무 출근시간 조회 (idx >= 2, 미퇴근 최신 레코드)
    // =========================================================
    public Map<String, Object> getOvertimeInfo(String username, String spjangcd) {
        MapSqlParameterSource dicParam = new MapSqlParameterSource();
        dicParam.addValue("username", username);
        dicParam.addValue("spjangcd", spjangcd);

        String sql = """
                SELECT TOP 1
                    t.starttime,
                    t.endtime,
                    t.idx,
                    t.remark,
                    t.mid_time
                FROM auth_user a
                LEFT JOIN tb_pb201 t
                    ON  t.perid    = a.personid
                    AND t.spjangcd = :spjangcd
                    AND t.idx      >= 2
                    /* 출근 기록이 있는 행만 추가근무로 본다.
                       휴가 승인이 만든 행은 출근 기록이 없는데 idx 가 2 이상일 수 있어,
                       그대로 두면 화면이 "추가근무 중" 으로 판단해 버튼이 틀어진다 (2026-11-09) */
                    AND t.starttime IS NOT NULL AND t.starttime <> ''
                    AND FORMAT(GETDATE(), 'dd')     = t.workday
                    AND FORMAT(GETDATE(), 'yyyyMM') = t.workym
                WHERE a.username  = :username
                  AND t.endtime   IS NULL
                ORDER BY t.idx DESC
                """;

        return this.sqlRunner.getRow(sql, dicParam);
    }

    // =========================================================
    // 직원코드 및 근무구분 조회
    // =========================================================
    public Map<String, Object> getPersonId(String username) {
        MapSqlParameterSource dicParam = new MapSqlParameterSource();
        dicParam.addValue("username", username);

        String sql = """
                SELECT
                    a.personid,
                    p.[PersonGroup_id]
                FROM auth_user a
                LEFT JOIN person p
                    ON p.id = a.personid
                WHERE a.username = :username
                """;

        return this.sqlRunner.getRow(sql, dicParam);
    }

    // =========================================================
    // 오늘 MAX(idx) 조회 (추가근무 출근 시 nextIdx 계산용)
    // =========================================================
    public int findMaxIdx(String spjangcd, String perId, String workym, String workday) {
        String sql = """
                SELECT ISNULL(MAX(idx), 0)
                FROM tb_pb201
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ?
                """;
        Integer result = jdbcTemplate.queryForObject(sql, Integer.class, spjangcd, perId, workym, workday);
        return result != null ? result : 0;
    }

    // =========================================================
    // 특정 idx 레코드 조회 (출근 시 기존 데이터 확인용)
    // =========================================================
    public Map<String, Object> findRecord(String spjangcd, String perId, String workym, String workday, int idx) {
        String sql = """
                SELECT spjangcd, workym, workday, perid, idx,
                       starttime, endtime, workcd, jitime, holiyn,
                       worknum, inflag, address, latitude, longitude, remark
                FROM tb_pb201
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ? AND idx = ?
                """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, spjangcd, perId, workym, workday, idx);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // =========================================================
    // 오늘 전체 레코드 조회 (퇴근 시 미퇴근 레코드 탐색용)
    // =========================================================
    public List<Map<String, Object>> findTodayAllRecords(String spjangcd, String perId, String workym, String workday) {
        String sql = """
                SELECT spjangcd, workym, workday, perid, idx,
                       starttime, endtime, workcd, jitime, holiyn,
                       worknum, inflag, address, latitude, longitude, remark
                FROM tb_pb201
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ?
                ORDER BY idx ASC
                """;
        return jdbcTemplate.queryForList(sql, spjangcd, perId, workym, workday);
    }

    // =========================================================
    // 유연근무 신청 여부 조회
    // =========================================================
    public Map<String, Object> findFlexibleWork(String spjangcd, String perId, String today, String workcd) {
        String sql = """
                SELECT TOP 1 id
                FROM tb_pb204
                WHERE spjangcd = ? AND perid = ? AND frdate <= ? AND todate >= ? AND workcd = ? AND fixflag = '1'
                """;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, spjangcd, perId, today, today, workcd);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // =========================================================
    // 출근 저장 (INSERT or UPDATE)
    // =========================================================
    @Transactional
    public void saveCommute(String spjangcd, String perId, String workym, String workday, int idx,
                            Integer weekNum, String holiyn, String starttime, String inFlag,
                            String workcd, String address, String latitude, String longitude,
                            Integer jitime, String remark) {
        String checkSql = """
                SELECT COUNT(*) FROM tb_pb201
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ? AND idx = ?
                """;
        int count = jdbcTemplate.queryForObject(checkSql, Integer.class, spjangcd, perId, workym, workday, idx);

        if (count > 0) {
            // UPDATE (기존 레코드 - 연차/반차 등이 있는 경우 출근시간만 갱신)
            jdbcTemplate.update("""
                    UPDATE tb_pb201
                    SET starttime = ?, inflag = ?, jitime = ?,
                        worknum = ?, holiyn = ?,
                        address = ?, latitude = ?, longitude = ?,
                        remark  = ?
                    WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ? AND idx = ?
                    """,
                    starttime, inFlag, jitime,
                    weekNum, holiyn,
                    address, latitude, longitude, remark,
                    spjangcd, perId, workym, workday, idx);
        } else {
            // INSERT (신규 레코드)
            jdbcTemplate.update("""
                    INSERT INTO tb_pb201
                        (spjangcd, workym, workday, perid, idx,
                         worknum, holiyn, starttime, inflag, workcd,
                         jitime, address, latitude, longitude, remark)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    spjangcd, workym, workday, perId, idx,
                    weekNum, holiyn, starttime, inFlag, workcd,
                    jitime, address, latitude, longitude, remark);
        }
    }

    // =========================================================
    // 중간보고 저장
    //  두 군데에 쓴다.
    //   (1) tb_pb201.mid_* — 그 근무의 <b>마지막</b> 중간보고. 덮어쓴다.
    //       출퇴근현황·대시보드·일별 근태현황이 이 값을 본다. 기존 그대로다.
    //   (2) tb_pb211 — 이력. 누를 때마다 한 행씩 쌓인다 (2026-11-26 주원 요청).
    //       출근 기록을 지우면 FK(ON DELETE CASCADE)가 이력도 같이 지운다.
    //       별도 행이던 2026-10-30 에 "출근을 지웠다 다시 등록하면 옛 중간보고가
    //       되살아나던" 문제를 DB 가 막는다.
    // =========================================================
    @Transactional
    public void saveMidReport(String spjangcd, String perId, String workym, String workday, int idx,
                              String midTime, String address,
                              String latitude, String longitude, String remark,
                              String inFlag) {
        jdbcTemplate.update("""
                UPDATE tb_pb201
                SET mid_time      = ?,
                    mid_address   = ?,
                    mid_latitude  = ?,
                    mid_longitude = ?,
                    mid_remark    = ?
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ? AND idx = ?
                """,
                midTime, address, latitude, longitude, remark,
                spjangcd, perId, workym, workday, idx);

        saveMidReportHistory(spjangcd, perId, workym, workday, idx,
                midTime, address, latitude, longitude, remark, inFlag);
    }

    /**
     * 중간보고 이력 한 줄을 tb_pb211 에 쌓는다.
     *
     * <p>여기서 터져도 중간보고 자체는 성공시킨다. 테이블이 아직 없는 사업체
     * (DDL 미실행)에서 저장이 통째로 막히면 안 되기 때문이다 — 위 UPDATE 는
     * 이미 끝났고, 이력은 없어도 기존 화면들이 전부 그대로 돈다.
     * 실패는 로그로만 남긴다.
     *
     * <p>seq 는 서버가 정한다. 그 근무 레코드(idx)의 MAX(seq)+1 이다.
     * 화면이 정하면 두 번 연속 누를 때 같은 번호가 되어 서로 덮어쓴다.
     */
    private void saveMidReportHistory(String spjangcd, String perId, String workym, String workday, int idx,
                                      String midTime, String address,
                                      String latitude, String longitude, String remark,
                                      String inFlag) {
        try {
            Integer maxSeq = jdbcTemplate.queryForObject("""
                    SELECT ISNULL(MAX(seq), 0) FROM tb_pb211
                    WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ? AND idx = ?
                    """, Integer.class, spjangcd, perId, workym, workday, idx);
            int seq = (maxSeq == null ? 0 : maxSeq) + 1;

            jdbcTemplate.update("""
                    INSERT INTO tb_pb211
                        (spjangcd, perid, workym, workday, idx, seq,
                         reptime, inflag, address, latitude, longitude, remark, regdate)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, GETDATE())
                    """,
                    spjangcd, perId, workym, workday, idx, seq,
                    midTime, inFlag, address, latitude, longitude, remark);
        } catch (Exception e) {
            log.warn("중간보고 이력(tb_pb211) 적재 실패 - 중간보고 자체는 저장됐습니다. "
                    + "perid={} work={}{} idx={}", perId, workym, workday, idx, e);
        }
    }

    // =========================================================
    // 퇴근 저장 (UPDATE)
    // =========================================================
    @Transactional
    public void saveEndtime(String spjangcd, String perId, String workym, String workday, int idx,
                            String endtime, String remark, String inFlag, String workyn,
                            int jotime, String workcd,
                            String outAddress, String outLatitude, String outLongitude,
                            BigDecimal worktime, BigDecimal nomaltime, BigDecimal overtime,
                            BigDecimal nighttime, BigDecimal holitime) {
        jdbcTemplate.update("""
                UPDATE tb_pb201
                SET endtime       = ?,
                    out_remark    = ?,
                    inflag        = ?,
                    workyn        = ?,
                    jotime        = ?,
                    workcd        = ?,
                    out_address   = ?,
                    out_latitude  = ?,
                    out_longitude = ?,
                    worktime      = ?,
                    nomaltime     = ?,
                    overtime      = ?,
                    nighttime     = ?,
                    holitime      = ?
                WHERE spjangcd = ? AND perid = ? AND workym = ? AND workday = ? AND idx = ?
                """,
                endtime, remark, inFlag, workyn, jotime, workcd,
                outAddress, outLatitude, outLongitude,
                worktime, nomaltime, overtime, nighttime, holitime,
                spjangcd, perId, workym, workday, idx);
    }

}
