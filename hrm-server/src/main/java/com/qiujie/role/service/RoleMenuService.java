package com.qiujie.role.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.role.entity.RoleMenu;
import com.qiujie.menu.entity.Menu;
import com.qiujie.menu.mapper.MenuMapper;
import com.qiujie.role.mapper.RoleMapper;
import com.qiujie.role.mapper.RoleMenuMapper;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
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
 * <p>
 * 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-02-28
 */
@Service
public class RoleMenuService extends ServiceImpl<RoleMenuMapper, RoleMenu> {

    @Autowired
    private RoleMapper roleMapper;

    @Autowired
    private MenuMapper menuMapper;

    /**
     * 为角色设置菜单。
     * <p>
     * 语义是整体覆盖：先清空该角色的全部授权，再按传入集合重建。
     * 因此写入前必须确认角色和每个菜单都存在，否则会留下指向不存在对象的孤儿授权；
     * 同时要去重，保证「角色 + 菜单」只有一条记录。
     * </p>
     *
     * @param roleId  角色 id
     * @param menuIds 菜单 id 集合，空集合表示清空该角色的全部授权
     * @return 设置结果
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO setMenu(Integer roleId, List<Integer> menuIds) {
        if (roleId == null || this.roleMapper.selectById(roleId) == null) {
            return Response.error("角色不存在或已删除");
        }
        // 前端提交的是「勾选 + 半选」的合并结果，父子节点同时被选中时会产生重复
        Set<Integer> distinctMenuIds = menuIds == null
                ? Collections.emptySet()
                : menuIds.stream().filter(Objects::nonNull)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        // 逻辑删除的菜单不会出现在 selectBatchIds 结果里，数量对不上即视为无效 id
        if (!distinctMenuIds.isEmpty()) {
            List<Menu> existing = this.menuMapper.selectBatchIds(distinctMenuIds);
            if (existing.size() != distinctMenuIds.size()) {
                Set<Integer> found = existing.stream().map(Menu::getId).collect(Collectors.toSet());
                List<Integer> missing = distinctMenuIds.stream()
                        .filter(menuId -> !found.contains(menuId))
                        .toList();
                return Response.error("菜单不存在或已删除：" + missing);
            }
        }
        remove(new QueryWrapper<RoleMenu>().eq("role_id", roleId));
        for (Integer menuId : distinctMenuIds) {
            save(new RoleMenu().setRoleId(roleId).setMenuId(menuId));
        }
        return Response.success();
    }

    /**
     * 获取角色的菜单
     *
     * @param roleId
     * @return
     */
    public ResponseDTO queryByRoleId(Integer roleId) {
        List<RoleMenu> list = list(new QueryWrapper<RoleMenu>().eq("role_id", roleId));
        return Response.success(list);
    }


}




