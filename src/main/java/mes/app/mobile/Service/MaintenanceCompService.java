package mes.app.mobile.Service;

import mes.domain.services.SqlRunner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class MaintenanceCompService {

    @Autowired
    SqlRunner sqlRunner;

    @Autowired
    NamedParameterJdbcTemplate namedParameterJdbcTemplate;

    // ── 사용자 정보 조회 ───────────────────────────────────────
    public Map<String, Object> getUserInfo(String username) {
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("username", username);

        // 잔여연차는 사번(person.Code)으로 붙인다 — AnnualLeaveSql 참고
        String sql = """
                SELECT TOP 1
                    a.username,
                    a.first_name,
                    p.id,
                    ann.restnum,
                    t.sttime
                FROM auth_user a
                LEFT JOIN person p ON p.id = a.personid
                LEFT JOIN tb_pbcont t ON t.flag = RIGHT('0' + CAST(p.PersonGroup_id AS VARCHAR), 2)
                """ + AnnualLeaveSql.OUTER_APPLY_BY_PERSON + """
                WHERE a.username = :username
                """;

        return this.sqlRunner.getRow(sql, param);
    }

    // ── 현장 목록 조회 (TB_E601) ──────────────────────────────
    public List<Map<String, Object>> getSiteList(String spjangcd, String keyword, String equpcd, String tel, String actgubun,
                                                 String cltnum, String emtelnum) {
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);

        String sql = """
                SELECT
                    e.actcd,
                    e.actnm,
                    e.cltcd,
                    e.cltnum,
                    e.actgubun,
                    e.bildyd,
                    e.bildlv,
                    e.bildju,
                    e.bilddate,
                    e.actperid,
                    e.actpernm,
                    e.divicd,
                    jc.divinm,
                    e.actmail,
                    e.tel,
                    e.hp,
                    e.fax,
                    e.areacd,
                    e.gareacd,
                    e.zipcode,
                    e.address,
                    e.address2,
                    e.stdate,
                    e.enddate,
                    e.gubun,
                    e.remark
                FROM TB_E601 e
                LEFT JOIN TB_JC002 jc ON e.divicd   = jc.divicd
                                     AND e.spjangcd  = jc.spjangcd
                WHERE e.spjangcd = :spjangcd
                """;

        if (keyword != null && !keyword.trim().isEmpty()) {
            sql += " AND e.actnm LIKE :keyword";
            param.addValue("keyword", "%" + keyword.trim() + "%");
        }

        if (equpcd != null && !equpcd.trim().isEmpty()) {
            // 승강기번호는 TB_E611.elno 다. 예전에는 equpcd(호기코드 001·002)를 봤는데
            // 그건 어느 현장에나 있어서 '001' 하나로 거의 전 현장이 걸렸고,
            // 정작 PB 호기등록 탭의 승강기번호(7자리)로는 한 건도 못 찾았다. 2026-12-01 정정.
            sql += " AND EXISTS (SELECT 1 FROM TB_E611 q WHERE q.spjangcd = e.spjangcd AND q.actcd = e.actcd AND q.elno LIKE :equpcd)";
            param.addValue("equpcd", "%" + equpcd.trim() + "%");
        }

        if (tel != null && !tel.trim().isEmpty()) {
            // 전화번호: '-' 포맷 무시하고 숫자만 비교 (웹 화면과 같은 방식)
            sql += " AND REPLACE(e.tel, '-', '') LIKE :tel";
            param.addValue("tel", "%" + tel.trim().replace("-", "") + "%");
        }

        if (actgubun != null && !actgubun.trim().isEmpty()) {
            sql += " AND e.actgubun = :actgubun";
            param.addValue("actgubun", actgubun.trim());
        }

        if (cltnum != null && !cltnum.trim().isEmpty()) {
            sql += " AND e.cltnum LIKE :cltnum";   // 프로젝트번호
            param.addValue("cltnum", "%" + cltnum.trim() + "%");
        }

        if (emtelnum != null && !emtelnum.trim().isEmpty()) {
            // 비상통화장치번호 (호기 TB_E611)
            sql += " AND EXISTS (SELECT 1 FROM TB_E611 q2 WHERE q2.spjangcd = e.spjangcd AND q2.actcd = e.actcd AND q2.emtelnum LIKE :emtelnum)";
            param.addValue("emtelnum", "%" + emtelnum.trim() + "%");
        }

        sql += " ORDER BY e.actnm ASC";
        return this.sqlRunner.getRows(sql, param);
    }

    // ── 호기 목록 조회 (TB_E611) ──────────────────────────────
    public List<Map<String, Object>> getEqupList(String spjangcd, String actcd) {
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);
        param.addValue("actcd",    actcd);

        String sql = """
                SELECT equpcd, equpnm, actcd
                FROM TB_E611 WITH(NOLOCK)
                WHERE spjangcd = :spjangcd
                  AND actcd    = :actcd
                ORDER BY equpcd ASC
                """;

        return this.sqlRunner.getRows(sql, param);
    }

    /**
     * 호기 한 대의 상세 정보 (TB_E611 + 코드표).
     *
     * PB 「보수현장등록 > 호기등록」 탭에 보이는 값들이다. 분류·구분·용도 같은
     * 항목은 TB_E611 에 코드로만 들어 있어 코드표를 붙여 이름을 꺼낸다.
     * 코드표는 custcd 까지 맞춰야 한다 — spjangcd 만으로 조인하면 TB_E000 에서
     * 행이 두 배로 늘어난다.
     *
     * kind(2자리 코드)는 맞는 코드표를 찾지 못해 뺐다. 도어방식은 inver(TB_E007)다.
     * TB_E055(doorcd)는 3자리라 한 건도 붙지 않는다.
     */
    public Map<String, Object> getEqupDetail(String spjangcd, String actcd, String equpcd) {
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);
        param.addValue("actcd",    actcd);
        param.addValue("equpcd",   equpcd);

        String sql = """
                SELECT
                    q.actcd, q.equpcd, q.equpnm,
                    q.elno,                                  -- 승강기번호
                    q.dong, q.ho,
                    cl.classnm   AS classnm,                 -- 분류
                    gb.elignm    AS gubunnm,                 -- 구분
                    au.eliynm    AS ausenm,                  -- 용도
                    ev.elijnm    AS evnm,                    -- E/V 종류
                    fm.elifnm    AS formnm,                  -- 형식
                    mn.manunm    AS jejaknm,                 -- 제작사
                    md.mdnm      AS modelnm,                 -- 모델명
                    iv.invernm   AS doornm,                  -- 도어방식 (TB_E007 은 이름과 달리 도어 개폐방식이다)
                    sp.prospnm   AS sppednm,                 -- 정격속도
                    q.nperson, q.height,
                    q.emtelnum,                              -- 비상통화장치번호
                    q.stgugan, q.endgugan, q.gugan,
                    q.evmon, q.evju,
                    q.kcstdate, q.kcenddate,
                    q.gunsang, q.moter, q.rof, q.rail, q.jeoban,
                    q.remark
                FROM TB_E611 q WITH(NOLOCK)
                LEFT JOIN TB_E000 cl ON cl.custcd = q.custcd AND cl.spjangcd = q.spjangcd
                                    AND cl.classcd = q.class
                LEFT JOIN TB_E002 gb ON gb.custcd = q.custcd AND gb.spjangcd = q.spjangcd
                                    AND gb.eligcd = q.gubun
                LEFT JOIN TB_E003 au ON au.custcd = q.custcd AND au.spjangcd = q.spjangcd
                                    AND au.eliycd = q.ause
                LEFT JOIN TB_E004 ev ON ev.custcd = q.custcd AND ev.spjangcd = q.spjangcd
                                    AND ev.elijcd = q.evcd
                LEFT JOIN TB_E005 fm ON fm.custcd = q.custcd AND fm.spjangcd = q.spjangcd
                                    AND fm.elifcd = q.form
                LEFT JOIN TB_E001 mn ON mn.custcd = q.custcd AND mn.spjangcd = q.spjangcd
                                    AND mn.manucd = q.jejak
                LEFT JOIN TB_E006 md ON md.custcd = q.custcd AND md.spjangcd = q.spjangcd
                                    AND md.manucd = q.jejak AND md.mdcd = q.model
                LEFT JOIN TB_E007 iv ON iv.custcd = q.custcd AND iv.spjangcd = q.spjangcd
                                    AND iv.invercd = q.inver
                LEFT JOIN TB_E008 sp ON sp.custcd = q.custcd AND sp.spjangcd = q.spjangcd
                                    AND sp.prospcd = q.spped
                WHERE q.spjangcd = :spjangcd
                  AND q.actcd    = :actcd
                  AND q.equpcd   = :equpcd
                """;

        return this.sqlRunner.getRow(sql, param);
    }

    // ── 고장처리결과 목록 조회 (TB_E411) ─────────────────────
    public List<Map<String, Object>> getCompList(
            String fromDate, String toDate, String actnm, String spjangcd) {

        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);
        param.addValue("fromDate", fromDate);
        param.addValue("toDate",   toDate);

        String sql = """
                SELECT
                    e.compdate,
                    e.compnum,
                    e.comptime,
                    e.recedate,
                    e.recenum,
                    e.recetime,
                    e.arrivdate,
                    e.arrivtime,
                    e.actcd,
                    e.actnm,
                    e.equpcd,
                    e.equpnm,
                    e.contremark,
                    e.remoremark,
                    e.resuremark,
                    e.resultcd,
                    e.customer,
                    e.remark,
                    e.perid,
                    j.pernm,
                    jc.divinm
                FROM TB_E411 e
                LEFT JOIN TB_JA001 j  ON j.perid    = 'p' + e.perid
                                     AND j.spjangcd  = e.spjangcd
                LEFT JOIN TB_JC002 jc ON j.divicd   = jc.divicd
                WHERE e.spjangcd = :spjangcd
                  AND e.compdate BETWEEN :fromDate AND :toDate
                """;

        if (actnm != null && !actnm.isBlank()) {
            sql += " AND e.actnm LIKE :actnm";
            param.addValue("actnm", "%" + actnm.trim() + "%");
        }

        sql += " ORDER BY e.compdate DESC, e.compnum DESC";
        return this.sqlRunner.getRows(sql, param);
    }

    // ── 고장처리결과 등록 (TB_E411 INSERT) ───────────────────
    public void saveComp(
            String spjangcd,
            String compdate,
            String comptime,
            String recedate,
            String recetime,
            String arrivdate,
            String arrivtime,
            String actcd,
            String actnm,
            String equpcd,
            String equpnm,
            String contremark,
            String remoremark,
            String resuremark,
            String resultcd,
            String customer,
            String remark,
            String perid) {

        // compnum 채번
        String compnum = getNextCompnum(spjangcd, compdate);

        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd",   spjangcd);
        param.addValue("compdate",   compdate);
        param.addValue("compnum",    compnum);
        param.addValue("comptime",   comptime);
        param.addValue("recedate",   recedate);
        param.addValue("recetime",   recetime);
        param.addValue("arrivdate",  arrivdate);
        param.addValue("arrivtime",  arrivtime);
        param.addValue("actcd",      actcd);
        param.addValue("actnm",      actnm);
        param.addValue("equpcd",     equpcd);
        param.addValue("equpnm",     equpnm);
        param.addValue("contremark", contremark);
        param.addValue("remoremark", remoremark);
        param.addValue("resuremark", resuremark);
        param.addValue("resultcd",   resultcd);
        param.addValue("customer",   customer);
        param.addValue("remark",     remark);
        param.addValue("perid",      perid);
        param.addValue("inperid",    perid);
        param.addValue("indate",     compdate);

        String sql = """
                INSERT INTO TB_E411
                    (spjangcd, compdate, compnum, comptime,
                     recedate, recetime, arrivdate, arrivtime,
                     actcd, actnm, equpcd, equpnm,
                     contremark, remoremark, resuremark, resultcd,
                     customer, remark,
                     perid, inperid, indate)
                VALUES
                    (:spjangcd, :compdate, :compnum, :comptime,
                     :recedate, :recetime, :arrivdate, :arrivtime,
                     :actcd, :actnm, :equpcd, :equpnm,
                     :contremark, :remoremark, :resuremark, :resultcd,
                     :customer, :remark,
                     :perid, :inperid, :indate)
                """;

        namedParameterJdbcTemplate.update(sql, param);
    }

    // ── compnum 채번 (001 ~ 999) ──────────────────────────────
    private String getNextCompnum(String spjangcd, String compdate) {
        MapSqlParameterSource param = new MapSqlParameterSource();
        param.addValue("spjangcd", spjangcd);
        param.addValue("compdate", compdate);

        String sql = """
                SELECT ISNULL(MAX(CAST(compnum AS INT)), 0) + 1
                FROM TB_E411
                WHERE spjangcd = :spjangcd
                  AND compdate = :compdate
                """;

        Integer next = namedParameterJdbcTemplate.queryForObject(sql, param, Integer.class);
        if (next == null) next = 1;
        return String.format("%03d", next);
    }
}
