package com.qiujie.role.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.role.entity.Role;
import com.qiujie.role.entity.StaffRole;
import com.qiujie.role.mapper.RoleMapper;
import com.qiujie.role.mapper.StaffRoleMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * @Author qiujie
 * @Date 2022/3/1
 * @Version 1.0
 */

@Service
public class StaffRoleService extends ServiceImpl<StaffRoleMapper, StaffRole> {

    @Autowired
    private RoleMapper roleMapper;

    /**
     * 为员工设置角色，整体覆盖语义。
     * 员工是否存在由调用方（StaffController）先行校验，这里只负责角色校验与去重，
     * 避免 role 包反向依赖 staff 包形成循环。
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO setRole(Integer staffId, List<Integer> roleIds) {
        Set<Integer> distinctRoleIds = roleIds == null
                ? Collections.emptySet()
                : roleIds.stream().filter(Objects::nonNull)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!distinctRoleIds.isEmpty()) {
            List<Role> existing = this.roleMapper.selectBatchIds(distinctRoleIds);
            if (existing.size() != distinctRoleIds.size()) {
                Set<Integer> found = existing.stream().map(Role::getId).collect(Collectors.toSet());
                List<Integer> missing = distinctRoleIds.stream()
                        .filter(roleId -> !found.contains(roleId))
                        .toList();
                return Response.error("角色不存在或已删除：" + missing);
            }
        }
        remove(new QueryWrapper<StaffRole>().eq("staff_id", staffId));
        for (Integer roleId : distinctRoleIds) {
            save(new StaffRole().setStaffId(staffId).setRoleId(roleId));
        }
        return Response.success();
    }

    public ResponseDTO queryByStaffId(Integer staffId) {
        List<StaffRole> list = list(new QueryWrapper<StaffRole>().eq("staff_id", staffId));
        return Response.success(list);
    }
}
