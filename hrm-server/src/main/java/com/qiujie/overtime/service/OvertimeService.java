package com.qiujie.overtime.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.leave.entity.Leave;
import com.qiujie.overtime.entity.Overtime;
import com.qiujie.attendance.enums.AttendanceStatusEnum;
import com.qiujie.leave.enums.LeaveEnum;
import com.qiujie.overtime.enums.OvertimeEnum;
import com.qiujie.overtime.mapper.OvertimeMapper;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.util.EnumUtil;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * <p>
 * 加班表 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-03-28
 */
@Service
public class OvertimeService extends ServiceImpl<OvertimeMapper, Overtime> {


    public ResponseDTO add(Overtime overtime) {
        if (save(overtime)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO delete(Integer id) {
        if (removeById(id)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO deleteBatch(List<Integer> ids) {
        if (removeBatchByIds(ids)) {
            return Response.success();
        }
        return Response.error();
    }


    public ResponseDTO edit(Overtime overtime) {
        if (updateById(overtime)) {
            return Response.success();
        }
        return Response.error();
    }


    public ResponseDTO query(Integer id) {
        Overtime overtime = getById(id);
        if (overtime != null) {
            return Response.success(overtime);
        }
        return Response.error();
    }

    public ResponseDTO queryByDeptIdAndTypeNum(Integer deptId,String typeNum) {
        OvertimeEnum type = EnumUtil.fromValue(OvertimeEnum.class, typeNum);
        if (type == null) {
            // 前端拿到的类型名不在枚举内时直接返回业务错误，避免 eq(null) 生成 `type_num IS NULL`
            return Response.error("加班类型不正确");
        }
        QueryWrapper<Overtime> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("dept_id", deptId).eq("type_num", type);
        Overtime one = getOne(queryWrapper);
        if (one != null) {
            return Response.success(one);
        }
        // 明确告知「未配置」，由前端提示用户先到部门设置里配置，而不是笼统的「失败」
        return Response.error("该部门未配置「" + type.getMessage() + "」的加班规则");
    }


    public ResponseDTO setOvertime(Overtime overtime) {
        if (overtime.getDeptId() == null || overtime.getTypeNum() == null) {
            return Response.error("部门和加班类型不能为空");
        }
        // 单条 upsert 完成「有则覆盖、无则新增」，并发保存或重复点击都不会产生重复行
        if (getBaseMapper().upsert(overtime) > 0) {
            return Response.success();
        }
        return Response.error();
    }


    /**
     * 获取所有加班类型
     * @return
     */
    public ResponseDTO queryAll() {
        List<Map<String, Object>> enumList = EnumUtil.getEnumList(OvertimeEnum.class);
        for (Map<String, Object> map : enumList) {
            for (OvertimeEnum overtimeEnum : OvertimeEnum.values()) {
                if (map.get("code") == overtimeEnum.getCode()) {
                    map.put("lowerLimit", overtimeEnum.getLowerLimit());
                }
            }
        }
        return Response.success(enumList);
    }


}




