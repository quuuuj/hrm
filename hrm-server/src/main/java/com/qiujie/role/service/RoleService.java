package com.qiujie.role.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.role.entity.Role;
import com.qiujie.role.entity.RoleMenu;
import com.qiujie.role.entity.StaffRole;
import com.qiujie.role.mapper.RoleMapper;
import com.qiujie.role.mapper.RoleMenuMapper;
import com.qiujie.role.mapper.StaffRoleMapper;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * <p>
 * 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-02-28
 */
@Service
public class RoleService extends ServiceImpl<RoleMapper, Role> {

    @Autowired
    private RoleMenuMapper roleMenuMapper;

    @Autowired
    private StaffRoleMapper staffRoleMapper;

    public ResponseDTO add(Role role) {
        if (save(role)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 删除角色，同时清除该角色授予的菜单与员工绑定关系。
     * 角色本身是逻辑删除，关联表没有逻辑删除列，必须物理删除——
     * 否则已删角色仍会通过 join 授出权限，而界面上又看不到它，无法再解绑。
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO delete(Integer id) {
        if (!removeById(id)) {
            return Response.error();
        }
        this.roleMenuMapper.delete(new QueryWrapper<RoleMenu>().eq("role_id", id));
        this.staffRoleMapper.delete(new QueryWrapper<StaffRole>().eq("role_id", id));
        return Response.success();
    }

    public ResponseDTO edit(Role role) {
        if (updateById(role)) {
            return Response.success();
        }
        return Response.error();
    }


    public ResponseDTO query(Integer id) {
        Role role = getById(id);
        if (role != null) {
            return Response.success(role);
        }
        return Response.error();
    }

    public ResponseDTO queryAll() {
        List<Role> list = list();
        return Response.success(list);
    }


    public ResponseDTO list(Integer current, Integer size, String name) {
        IPage<Role> config = new Page<>(current, size);
        QueryWrapper<Role> wrapper = null;
        if (StringUtils.hasText(name)) {
            wrapper = new QueryWrapper<>();
            wrapper.like("name", name);
        }
        IPage<Role> page = page(config, wrapper);
        // 将响应数据填充到map中
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", page.getRecords());
        return Response.success(map);
    }

}




