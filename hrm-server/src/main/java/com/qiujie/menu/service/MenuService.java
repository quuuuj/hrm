package com.qiujie.menu.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.menu.entity.Menu;
import com.qiujie.menu.mapper.MenuMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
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
public class MenuService extends ServiceImpl<MenuMapper, Menu> {

    /**
     * 一级菜单
     */
    private static final int LEVEL_ROOT = 0;
    /**
     * 权限点：挂在二级菜单下的最小粒度
     */
    private static final int LEVEL_PERMISSION = 2;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;
    /**
     * 编码最终会拼进前端路由路径（views/{code}/{code}），只允许字母、数字、下划线和中划线
     */
    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,19}$");
    private static final int MAX_NAME_LENGTH = 20;
    private static final int MAX_ICON_LENGTH = 20;
    private static final int MAX_PERMISSION_LENGTH = 100;
    private static final int MAX_REMARK_LENGTH = 200;

    @Autowired
    private MenuMapper menuMapper;

    /**
     * 新增菜单。编号、名称、层级与父级都必须通过校验后才落库，避免产生
     * 层级为空、名称缺失或挂在不存在父级下的孤儿菜单。
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO add(Menu menu) {
        if (menu == null) {
            return Response.error("菜单信息不能为空");
        }
        ResponseDTO invalid = validateAndNormalize(menu, null);
        if (invalid != null) {
            return invalid;
        }
        try {
            if (save(menu)) {
                return Response.success();
            }
        } catch (DuplicateKeyException duplicate) {
            // 并发新增同一编号时由 uk_menu_code_active 兜底
            return Response.error("菜单编号「" + menu.getCode() + "」已存在");
        }
        return Response.error();
    }

    /**
     * 删除菜单，连同其全部子孙菜单一并逻辑删除。
     * <p>
     * 只删父级会让子菜单继续留在库里继续授出权限，但已挂不到任何一级菜单上：
     * 角色页看不到、也撤不掉这些授权。因此删除时同步清除指向本次删除范围的
     * per_role_menu 授权行，保证权限随菜单一起失效。
     * </p>
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO delete(Integer id) {
        if (id == null || getById(id) == null) {
            return Response.error("菜单不存在或已删除");
        }
        // 有效菜单很少，一次查出后在内存里按 parentId 展开全部子孙
        List<Menu> all = list(new QueryWrapper<>());
        Map<Integer, List<Integer>> childrenMap = all.stream()
                .filter(menu -> menu.getParentId() != null && menu.getParentId() != 0)
                .collect(Collectors.groupingBy(Menu::getParentId,
                        Collectors.mapping(Menu::getId, Collectors.toList())));
        Set<Integer> targetIds = new LinkedHashSet<>();
        Deque<Integer> queue = new ArrayDeque<>();
        queue.add(id);
        while (!queue.isEmpty()) {
            Integer menuId = queue.poll();
            if (targetIds.add(menuId)) {
                queue.addAll(childrenMap.getOrDefault(menuId, List.of()));
            }
        }
        this.menuMapper.deleteRoleMenuByMenuIds(targetIds);
        if (removeByIds(new ArrayList<>(targetIds))) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 更新菜单。只校验请求里出现的字段，未传的字段沿用库里的值，
     * 因此状态开关这类只改单个字段的调用不会被必填校验误伤。
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO edit(Menu menu) {
        if (menu == null || menu.getId() == null) {
            return Response.error("菜单 id 不能为空");
        }
        Menu existing = getById(menu.getId());
        if (existing == null) {
            return Response.error("菜单不存在或已删除");
        }
        ResponseDTO invalid = validateAndNormalize(menu, existing);
        if (invalid != null) {
            return invalid;
        }
        try {
            if (updateById(menu)) {
                return Response.success();
            }
        } catch (DuplicateKeyException duplicate) {
            return Response.error("菜单编号「" + menu.getCode() + "」已存在");
        }
        return Response.error();
    }


    public ResponseDTO query(Integer id) {
        Menu menu = getById(id);
        if (menu != null) {
            return Response.success(menu);
        }
        return Response.error();
    }

    /**
     * 查找所有启用中的菜单（含子菜单），供角色分配权限时渲染菜单树
     */
    public ResponseDTO queryAll() {
        return Response.success(buildTree(list(new QueryWrapper<Menu>().eq("status", 1))));
    }


    /**
     * 分页查询菜单树。
     * <p>
     * 名称搜索只匹配一级菜单：列表按一级菜单分页，命中后返回它下面的完整子树。
     * </p>
     */
    public ResponseDTO list(Integer current, Integer size, String name) {
        int pageNo = current == null || current < 1 ? 1 : current;
        int pageSize = size == null || size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);

        List<Menu> roots = buildTree(list(new QueryWrapper<>()));
        if (StringUtils.hasText(name)) {
            String keyword = name.trim();
            roots = roots.stream()
                    .filter(root -> root.getName() != null && root.getName().contains(keyword))
                    .toList();
        }
        int total = roots.size();
        List<Menu> pageList = roots.stream()
                .skip((long) (pageNo - 1) * pageSize)
                .limit(pageSize)
                .toList();

        Map<String, Object> result = new HashMap<>();
        result.put("pages", total == 0 ? 0 : (total + pageSize - 1) / pageSize);
        result.put("total", total);
        result.put("list", pageList);
        return Response.success(result);
    }

    public ResponseDTO queryByStaffId(Integer id) {
        return Response.success(buildTree(this.menuMapper.queryByStaffId(id)));
    }


    public ResponseDTO queryPermission(Integer id) {
        return Response.success(this.menuMapper.queryPermission(id));
    }

    /**
     * 把平铺的菜单列表组装成三级菜单树；父级缺失的孤儿节点不进入任何树，也不会报错
     */
    private List<Menu> buildTree(List<Menu> all) {
        Map<Integer, List<Menu>> childrenMap = all.stream()
                .filter(menu -> menu.getParentId() != null && menu.getParentId() != 0)
                .collect(Collectors.groupingBy(Menu::getParentId));
        for (Menu menu : all) {
            menu.setChildren(childrenMap.getOrDefault(menu.getId(), new ArrayList<>()));
        }
        return all.stream()
                .filter(menu -> levelOf(menu) == LEVEL_ROOT)
                .sorted((left, right) -> Integer.compare(left.getId(), right.getId()))
                .toList();
    }

    private static int levelOf(Menu menu) {
        return menu.getLevel() == null ? -1 : menu.getLevel();
    }

    /**
     * 校验并就地清洗菜单字段。
     *
     * @param menu     待写入的菜单
     * @param existing 更新场景下的库内记录，新增时为 null
     * @return 校验失败的错误响应，全部通过时返回 null
     */
    private ResponseDTO validateAndNormalize(Menu menu, Menu existing) {
        // null 表示「没传」（如状态开关只传 id + status），空串表示「用户清空了」，
        // 后者必须按必填校验拒绝，否则清空名称会被静默当成没传
        if (menu.getCode() != null && !StringUtils.hasText(menu.getCode())) {
            return Response.error("请输入菜单编号");
        }
        if (menu.getName() != null && !StringUtils.hasText(menu.getName())) {
            return Response.error("请输入菜单名称");
        }
        if (menu.getPermission() != null) {
            menu.setPermission(menu.getPermission().trim());
        }
        if (menu.getCode() != null) {
            menu.setCode(menu.getCode().trim());
        }
        if (menu.getName() != null) {
            menu.setName(menu.getName().trim());
        }
        if (menu.getIcon() != null) {
            menu.setIcon(menu.getIcon().trim());
        }

        String code = StringUtils.hasText(menu.getCode()) ? menu.getCode()
                : (existing == null ? null : existing.getCode());
        String name = StringUtils.hasText(menu.getName()) ? menu.getName()
                : (existing == null ? null : existing.getName());
        Integer level = menu.getLevel() != null ? menu.getLevel()
                : (existing == null ? null : existing.getLevel());
        Integer parentId = menu.getParentId() != null ? menu.getParentId()
                : (existing == null ? null : existing.getParentId());
        String permission = menu.getPermission() != null ? menu.getPermission()
                : (existing == null ? null : existing.getPermission());

        if (!StringUtils.hasText(code)) {
            return Response.error("请输入菜单编号");
        }
        if (!CODE_PATTERN.matcher(code).matches()) {
            return Response.error("菜单编号只能使用字母、数字、下划线和中划线，以字母或数字开头，最长 20 个字符");
        }
        if (!StringUtils.hasText(name)) {
            return Response.error("请输入菜单名称");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            return Response.error("菜单名称不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        if (menu.getIcon() != null && menu.getIcon().length() > MAX_ICON_LENGTH) {
            return Response.error("图标名称不能超过 " + MAX_ICON_LENGTH + " 个字符");
        }
        if (menu.getRemark() != null && menu.getRemark().length() > MAX_REMARK_LENGTH) {
            return Response.error("备注不能超过 " + MAX_REMARK_LENGTH + " 个字符");
        }
        if (level == null) {
            return Response.error("菜单层级不能为空");
        }
        if (level < LEVEL_ROOT || level > LEVEL_PERMISSION) {
            return Response.error("菜单层级只能是 0（一级菜单）、1（二级菜单）或 2（权限点）");
        }
        if (permission != null && permission.length() > MAX_PERMISSION_LENGTH) {
            return Response.error("权限标识不能超过 " + MAX_PERMISSION_LENGTH + " 个字符");
        }

        // 同一编号只能存在一条未删除的记录
        QueryWrapper<Menu> codeWrapper = new QueryWrapper<Menu>().eq("code", code);
        if (menu.getId() != null) {
            codeWrapper.ne("id", menu.getId());
        }
        if (count(codeWrapper) > 0) {
            return Response.error("菜单编号「" + code + "」已存在");
        }

        if (level == LEVEL_ROOT) {
            // 一级菜单固定挂在根上，忽略前端传来的 parentId
            menu.setParentId(0);
            return null;
        }

        if (parentId == null || parentId <= 0) {
            return Response.error("请选择父菜单");
        }
        if (Objects.equals(parentId, menu.getId())) {
            return Response.error("父菜单不能是菜单自身");
        }
        Menu parent = getById(parentId);
        if (parent == null) {
            return Response.error("父菜单不存在或已删除");
        }
        if (levelOf(parent) != level - 1) {
            return Response.error("层级不匹配：" + level + " 级菜单只能挂在 " + (level - 1) + " 级菜单下");
        }
        if (level == LEVEL_PERMISSION && !StringUtils.hasText(permission)) {
            return Response.error("请输入权限标识");
        }
        // 已有子菜单时改层级会让子菜单的层级整体错位，直接拒绝
        if (existing != null && !Objects.equals(existing.getLevel(), level)
                && count(new QueryWrapper<Menu>().eq("parent_id", menu.getId())) > 0) {
            return Response.error("该菜单下已有子菜单，不能修改层级");
        }
        return null;
    }
}