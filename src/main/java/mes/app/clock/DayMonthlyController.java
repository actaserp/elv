package mes.app.clock;

import lombok.extern.slf4j.Slf4j;
import mes.app.annotation.ApiProduct;
import mes.app.clock.service.DayMonthlyService;
import mes.domain.model.AjaxResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import javax.transaction.Transactional;
import java.util.*;

@Slf4j
@ApiProduct(ApiProduct.P02)
@RestController
@RequestMapping("/api/clock/DayMonthly")
public class DayMonthlyController {

    @Autowired
    private DayMonthlyService dayMonthlyService;

    // =========================================================
    // 일별 근태 목록 조회
    // =========================================================
    @GetMapping("/read")
    public AjaxResult getDayList(
            @RequestParam(value = "work_division", required = false) String work_division,
            @RequestParam(value = "serchday",      required = false) String serchday,
            @RequestParam(value = "depart",        required = false) String depart,
            @RequestParam(value = "officecd",      required = false) String officecd,
            // 기간 조회용. 셋이 모두 와야 기간 모드가 켜진다 — getDayList 주석 참고.
            // person_code 는 person.Code('p'+사번). 사원검색 팝업이 주는 값 그대로다.
            @RequestParam(value = "startday",      required = false) String startday,
            @RequestParam(value = "endday",        required = false) String endday,
            @RequestParam(value = "person_code",   required = false) String person_code,
            @RequestParam(value = "spjangcd")                        String spjangcd,
            HttpServletRequest request,
            Authentication auth) {

        long start = System.currentTimeMillis();

        AjaxResult result = new AjaxResult();

        if (serchday != null && serchday.contains("-")) {
            serchday = serchday.replaceAll("-", "");
        }
        // 화면은 date 입력이라 YYYY-MM-DD 로 온다. 저장 형식(YYYYMMDD)에 맞춘다.
        if (startday != null && startday.contains("-")) {
            startday = startday.replaceAll("-", "");
        }
        if (endday != null && endday.contains("-")) {
            endday = endday.replaceAll("-", "");
        }

        List<Map<String, Object>> items = this.dayMonthlyService.getDayList(
                work_division, serchday, spjangcd, depart, officecd, startday, endday, person_code);
        result.data = items;

        long end = System.currentTimeMillis();
        log.info("getDayList Controller 총 실행시간: {}ms", (end - start));

        return result;
    }

    // =========================================================
    // 중간보고 이력 조회 (tb_pb211)
    //
    //  테이블이 아직 없는 사업체(DDL 미실행)에서도 화면이 깨지지 않게 감싼다.
    //  조회 실패는 빈 목록 + 메시지로 돌려준다 — 여기서 500 이 나면 탭이
    //  빈 화면만 뜨고 왜 그런지 알 수 없다(월별 탭이 그 상태였다).
    // =========================================================
    @GetMapping("/midRead")
    public AjaxResult getMidReportList(
            @RequestParam(value = "startday",    required = false) String startday,
            @RequestParam(value = "endday",      required = false) String endday,
            @RequestParam(value = "person_code", required = false) String person_code,
            @RequestParam(value = "spjangcd")                      String spjangcd,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();

        // 화면은 date 입력이라 YYYY-MM-DD 로 온다. 저장 형식(YYYYMMDD)에 맞춘다.
        if (startday != null && startday.contains("-")) startday = startday.replaceAll("-", "");
        if (endday   != null && endday.contains("-"))   endday   = endday.replaceAll("-", "");

        if (startday == null || startday.length() != 8 || endday == null || endday.length() != 8) {
            result.success = false;
            result.message = "기간을 선택하세요.";
            result.data    = java.util.List.of();
            return result;
        }

        try {
            result.data = this.dayMonthlyService.getMidReportList(spjangcd, startday, endday, person_code);
        } catch (Exception e) {
            log.error("중간보고 이력 조회 실패 spjangcd={} {}~{}", spjangcd, startday, endday, e);
            result.success = false;
            result.message = "중간보고 이력을 읽지 못했습니다.";
            result.data    = java.util.List.of();
        }
        return result;
    }

    // =========================================================
    // 일별 근태 저장 (savedata)
    // =========================================================
    @PostMapping("/savedata")
    @Transactional
    public AjaxResult saveDayDataList(
            @RequestBody Map<String, Object> requestData,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();

        List<Map<String, Object>> dataList = (List<Map<String, Object>>) requestData.get("list");
        String spjangcd = (String) requestData.get("spjangcd");

        if (dataList == null || dataList.isEmpty()) {
            result.success = false;
            result.message = "저장할 데이터가 없습니다.";
            return result;
        }

        try {
            for (Map<String, Object> item : dataList) {
                // 시간 형식 검증
                String starttime = (String) item.get("starttime");
                String endtime   = (String) item.get("endtime");
                if (starttime != null && !starttime.trim().isEmpty() && !starttime.matches("^\\d{2}:\\d{2}$")) {
                    result.success = false;
                    result.message = "출근시간 형식이 올바르지 않습니다. (예: 09:30)";
                    return result;
                }
                if (endtime != null && !endtime.trim().isEmpty() && !endtime.matches("^\\d{2}:\\d{2}$")) {
                    result.success = false;
                    result.message = "퇴근시간 형식이 올바르지 않습니다. (예: 09:30)";
                    return result;
                }
                // 중간보고 시간도 화면에서 직접 고칠 수 있게 열었으므로 출퇴근과 같은 검증을 받는다
                String midtime = (String) item.get("mid_time");
                if (midtime != null && !midtime.trim().isEmpty() && !midtime.matches("^\\d{2}:\\d{2}$")) {
                    result.success = false;
                    result.message = "중간보고 시간 형식이 올바르지 않습니다. (예: 09:30)";
                    return result;
                }
                dayMonthlyService.saveDayData(item, spjangcd);
            }
            result.success = true;
        } catch (Exception e) {
            result.success = false;
            result.message = "저장 중 오류가 발생했습니다: " + e.getMessage();
        }

        return result;
    }

    // =========================================================
    // 일별 근태 수정 저장 (save - 마감 처리용)
    // =========================================================
    @PostMapping("/save")
    @Transactional
    public AjaxResult saveDayList(
            @RequestBody Map<String, Object> requestData,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();

        List<Map<String, Object>> dataList = (List<Map<String, Object>>) requestData.get("list");
        String spjangcd = (String) requestData.get("spjangcd");

        if (dataList == null || dataList.isEmpty()) {
            result.success = false;
            result.message = "저장할 데이터가 없습니다.";
            return result;
        }

        try {
            for (Map<String, Object> item : dataList) {
                String starttime = (String) item.get("starttime");
                String endtime   = (String) item.get("endtime");
                if (starttime != null && !starttime.trim().isEmpty() && !starttime.matches("^\\d{2}:\\d{2}$")) {
                    result.success = false;
                    result.message = "출근시간 형식이 올바르지 않습니다. (예: 09:30)";
                    return result;
                }
                if (endtime != null && !endtime.trim().isEmpty() && !endtime.matches("^\\d{2}:\\d{2}$")) {
                    result.success = false;
                    result.message = "퇴근시간 형식이 올바르지 않습니다. (예: 09:30)";
                    return result;
                }
                // 중간보고 시간도 화면에서 직접 고칠 수 있게 열었으므로 출퇴근과 같은 검증을 받는다
                String midtime = (String) item.get("mid_time");
                if (midtime != null && !midtime.trim().isEmpty() && !midtime.matches("^\\d{2}:\\d{2}$")) {
                    result.success = false;
                    result.message = "중간보고 시간 형식이 올바르지 않습니다. (예: 09:30)";
                    return result;
                }
                dayMonthlyService.saveDayMagam(item, spjangcd);
            }
            result.success = true;
        } catch (Exception e) {
            result.success = false;
            result.message = "저장 중 오류가 발생했습니다: " + e.getMessage();
        }

        return result;
    }

    // =========================================================
    // 일별 마감 취소 (MagamCancel)
    // =========================================================
    @PostMapping("/MagamCancel")
    @Transactional
    public AjaxResult DayMagamCancel(
            @RequestBody Map<String, Object> requestData,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();
        List<Map<String, Object>> dataList = (List<Map<String, Object>>) requestData.get("list");

        try {
            for (Map<String, Object> item : dataList) {
                String workym   = (String) item.get("workym");
                String spjangcd = (String) item.get("spjangcd");
                String workday  = (String) item.get("workday");
                String personid = String.valueOf(item.get("id"));
                dayMonthlyService.cancelDayMagam(spjangcd, personid, workym, workday);
            }
            result.success = true;
        } catch (Exception e) {
            result.success = false;
            result.message = "마감 취소 중 오류가 발생했습니다: " + e.getMessage();
        }

        return result;
    }

    // =========================================================
    // 근태구분 목록 조회
    // =========================================================
    @PostMapping("/workcdList")
    public AjaxResult getspjangcd(@RequestParam(value = "spjangcd") String spjangcd) {
        AjaxResult result = new AjaxResult();
        result.data = dayMonthlyService.workcdList(spjangcd);
        return result;
    }

    // =========================================================
    // 월정산 목록 조회
    // =========================================================
    @GetMapping("/MonthlyRead")
    public AjaxResult getMonthlyRead(
            @RequestParam(value = "person_name", required = false) String person_name,
            @RequestParam(value = "startdate",   required = false) String startdate,
            @RequestParam(value = "depart",      required = false) String depart,
            @RequestParam(value = "officecd",    required = false) String officecd,
            @RequestParam(value = "spjangcd")                      String spjangcd,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();

        if (startdate != null && startdate.contains("-")) {
            startdate = startdate.replaceAll("-", "");
        }

        List<Map<String, Object>> items = this.dayMonthlyService.getMonthlyReadList(person_name, startdate, spjangcd, depart, officecd);
        result.data = items;
        return result;
    }

    // =========================================================
    // 월정산 실행
    //   - 월마감된 인원이 있으면 중단하고 마감취소 안내
    // =========================================================
    @GetMapping("/getMonthlyList")
    public AjaxResult getMonthlyList(
            @RequestParam(value = "startdate", required = false) String startdate,
            @RequestParam(value = "spjangcd")                    String spjangcd) {

        AjaxResult result = new AjaxResult();

        if (startdate != null && startdate.contains("-")) {
            startdate = startdate.replaceAll("-", "");
        }

        Map<String, Object> summary = this.dayMonthlyService.insertWorkSummary(spjangcd, startdate);

        int fixedCount  = ((Number) summary.get("fixedCount")).intValue();
        int insertCount = ((Number) summary.get("insertCount")).intValue();

        result.data = summary;

        if (fixedCount > 0) {
            result.success = false;
            result.message = "이미 월 마감된 인원이 " + fixedCount + "명 있습니다.\n"
                           + "월 마감 취소 후 다시 정산해주세요.";
        } else if (insertCount == 0) {
            result.success = false;
            result.message = "일별마감 데이터가 없습니다.";
        } else {
            result.success = true;
            result.message = insertCount + "명 정산되었습니다.";
        }

        return result;
    }

    // =========================================================
    // 월정산 마감 저장
    // =========================================================
    @PostMapping("/MonthlysaveMagam")
    @Transactional
    public AjaxResult saveMonthlyMagamList(
            @RequestBody Map<String, Object> requestData,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();

        List<Map<String, Object>> dataList = (List<Map<String, Object>>) requestData.get("list");

        if (dataList == null || dataList.isEmpty()) {
            result.success = false;
            result.message = "저장할 데이터가 없습니다.";
            return result;
        }

        try {
            for (Map<String, Object> item : dataList) {
                dayMonthlyService.saveMonthlyMagam(item);
            }
            result.success = true;
        } catch (Exception e) {
            result.success = false;
            result.message = "저장 중 오류가 발생했습니다: " + e.getMessage();
        }

        return result;
    }

    // =========================================================
    // 월정산 삭제
    // =========================================================
    @PostMapping("/delete")
    @Transactional
    public AjaxResult deleteMonthlyList(
            @RequestBody Map<String, Object> requestData,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();
        List<Map<String, Object>> dataList = (List<Map<String, Object>>) requestData.get("list");

        try {
            for (Map<String, Object> item : dataList) {
                String  workym   = (String) item.get("workym");
                String  spjangcd = (String) item.get("spjangcd");
                int     personid = ((Number) item.get("personid")).intValue();
                dayMonthlyService.deleteMonthly(spjangcd, workym, personid);
            }
            result.success = true;
        } catch (Exception e) {
            result.success = false;
            result.message = "삭제 중 오류가 발생했습니다: " + e.getMessage();
        }

        return result;
    }

    // =========================================================
    // 월정산 마감 취소
    // =========================================================
    @PostMapping("/MonthlyCancelMagam")
    @Transactional
    public AjaxResult CancelMonthlyList(
            @RequestBody Map<String, Object> requestData,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();
        List<Map<String, Object>> dataList = (List<Map<String, Object>>) requestData.get("list");

        try {
            for (Map<String, Object> item : dataList) {
                String  workym   = (String) item.get("workym");
                String  spjangcd = (String) item.get("spjangcd");
                int     personid = ((Number) item.get("personid")).intValue();
                dayMonthlyService.cancelMonthlyMagam(spjangcd, workym, personid);
            }
            result.success = true;
        } catch (Exception e) {
            result.success = false;
            result.message = "마감 취소 중 오류가 발생했습니다: " + e.getMessage();
        }

        return result;
    }

    // =========================================================
    // 일별 근태 삭제 (deletedata) - 미마감 레코드만
    // =========================================================
    @PostMapping("/deletedata")
    @Transactional
    public AjaxResult deleteDataList(
            @RequestBody Map<String, Object> requestData,
            HttpServletRequest request,
            Authentication auth) {

        AjaxResult result = new AjaxResult();

        List<Map<String, Object>> dataList = (List<Map<String, Object>>) requestData.get("list");
        String spjangcd = (String) requestData.get("spjangcd");

        if (dataList == null || dataList.isEmpty()) {
            result.success = false;
            result.message = "삭제할 데이터가 없습니다.";
            return result;
        }

        int deleteCount = 0;

        try {
            for (Map<String, Object> item : dataList) {
                Object fixflagObj = item.get("fixflag");
                String fixflag    = fixflagObj != null ? String.valueOf(fixflagObj) : null;

                // fixflag가 "0" 또는 null일 때만 삭제 가능
                if (fixflag == null || "0".equals(fixflag) || "null".equalsIgnoreCase(fixflag)) {
                    String workymd = (String) item.get("workymd");
                    Object idObj   = item.get("id");

                    if (workymd == null || workymd.length() < 10 || idObj == null) continue;

                    String workym  = workymd.substring(0, 4) + workymd.substring(5, 7);
                    String workday = workymd.substring(8, 10);
                    String perid   = String.valueOf(((Number) idObj).intValue());

                    /* idx 가 없으면 지우지 않는다. 예전에는 조건 없이 그 날짜·사원의 행을
                       통째로 지워, 추가근무를 지우려다 일반근무까지 사라졌다.
                       옛 화면이 idx 를 안 보내면 1 로 넘겨 버리는 대신 건너뛴다 —
                       잘못 지우는 것보다 안 지워지는 쪽이 낫다. */
                    Object idxObj = item.get("idx");
                    if (idxObj == null) {
                        result.success = false;
                        result.message = "삭제할 근무 번호를 찾지 못했습니다. 화면을 새로 고친 뒤 다시 시도하세요.";
                        return result;
                    }
                    int idx = ((Number) idxObj).intValue();

                    deleteCount += dayMonthlyService.deleteDayData(spjangcd, perid, workym, workday, idx);
                }
            }
        } catch (Exception e) {
            result.success = false;
            result.message = "삭제 중 오류가 발생했습니다: " + e.getMessage();
            return result;
        }

        if (deleteCount > 0) {
            result.success = true;
            result.message = deleteCount + "건이 삭제되었습니다.";
        } else {
            result.success = false;
            result.message = "삭제할 데이터가 없습니다. \n(마감된 데이터는 삭제되지 않습니다)";
        }

        return result;
    }

    // =========================================================
    // 부서 목록 조회
    // =========================================================
    @GetMapping("/departList")
    public AjaxResult getDepartList(String spjangcd) {
        AjaxResult result = new AjaxResult();
        result.data = this.dayMonthlyService.getDepartList(spjangcd);
        return result;
    }

    // =========================================================
    // 팀 목록 조회 (TB_PZ012)
    // =========================================================
    @GetMapping("/teamList")
    public AjaxResult getTeamList(String spjangcd) {
        AjaxResult result = new AjaxResult();
        result.data = this.dayMonthlyService.getTeamList(spjangcd);
        return result;
    }
}
