package com.qiujie.leave.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.leave.enums.LeaveEnum;
import com.qiujie.leave.entity.Leave;
import com.qiujie.leave.mapper.LeaveMapper;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.util.EnumUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.annotation.Resource;

import java.util.List;

/**
 * <p>
 * 请假表 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-03-27
 */
@Service
public class LeaveService extends ServiceImpl<LeaveMapper, Leave> {

    @Autowired
    private LeaveMapper leaveMapper;

    public ResponseDTO add(Leave leave) {
        if (save(leave)) {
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

    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO deleteBatch(List<Integer> ids) {
        if (removeBatchByIds(ids)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO edit(Leave leave) {
        if (updateById(leave)) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO query(Integer id) {
        Leave leave = getById(id);
        if (leave != null) {
            return Response.success(leave);
        }
        return Response.error();
    }

    public ResponseDTO queryByDeptIdAndTypeNum(Integer deptId, Integer typeNum) {
        QueryWrapper<Leave> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("dept_id", deptId).eq("type_num", typeNum);
        Leave leave = getOne(queryWrapper);
        if (leave != null) {
            return Response.success(leave);
        }
        return Response.error();
    }

    public ResponseDTO setLeave(Leave leave) {
        if (leave.getDeptId() == null || leave.getTypeNum() == null) {
            return Response.error("部门和假期类型不能为空");
        }
        // 单条 upsert 完成「有则覆盖、无则新增」，并发保存或重复点击都不会产生重复行
        if (this.leaveMapper.upsert(leave) > 0) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO queryByDeptId(Integer id) {
        List<Leave> list = this.leaveMapper.selectList(new QueryWrapper<Leave>().eq("dept_id", id));
        return Response.success(list);
    }

    /**
     * 获取所有请假类型
     * @return
     */
    public ResponseDTO queryAll() {
        return Response.success(EnumUtil.getEnumList(LeaveEnum.class));
    }
}
