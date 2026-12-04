package com.qiujie.dept.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.dept.entity.Dept;
import com.qiujie.dept.mapper.DeptMapper;
import com.qiujie.dept.util.DeptCodeGenerator;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * <p>
 * 服务类
 * </p>
 *
 * @author qiujie
 * @since 2022-03-07
 */
@Service
public class DeptService extends ServiceImpl<DeptMapper, Dept> {

    @Autowired
    private DeptMapper deptMapper;

    public ResponseDTO add(Dept dept) {
        // 父级部门为 0 或未指定时视为根部门，不需要计算上班时间
        if (dept.getParentId() == null) {
            dept.setParentId(0);
        }
        if (dept.getParentId() != 0) {
            dept.setTotalWorkTime(calculateTotalWorkTime(dept));
        }
        // 编码由系统生成，忽略调用方传入的值；落库前先探测，避免撞上唯一索引
        dept.setCode(DeptCodeGenerator.nextAvailable(this::isCodeAvailable));
        if (save(dept)) {
            return Response.success();
        }
        return Response.error();
    }

    private boolean isCodeAvailable(String code) {
        return this.deptMapper.selectCount(new QueryWrapper<Dept>().eq("code", code)) == 0;
    }

    /**
     * 删除单个部门，连同其下属子孙部门一并删除。
     * 只要删除范围内任一部门仍有在职员工，则整体拒绝，不做部分删除。
     */
    @Transactional(rollbackFor = Exception.class)
    public ResponseDTO delete(Integer id) {
        // 一次查出全部有效部门，在内存中构建 id → 部门、parentId → 子部门 id 两张表
        List<Dept> all = this.deptMapper.selectIdAndParentId();
        Map<Integer, Dept> deptMap = all.stream()
                .collect(Collectors.toMap(Dept::getId, dept -> dept));
        Map<Integer, List<Integer>> childrenMap = all.stream()
                .collect(Collectors.groupingBy(Dept::getParentId,
                        Collectors.mapping(Dept::getId, Collectors.toList())));

        if (!deptMap.containsKey(id)) {
            return Response.error("部门 ID=" + id + " 不存在或已删除");
        }
        // 从该部门出发按 parentId 展开，得到「部门 + 全部子孙部门」
        Set<Integer> targetIds = new LinkedHashSet<>();
        Deque<Integer> queue = new ArrayDeque<>();
        queue.add(id);
        while (!queue.isEmpty()) {
            Integer deptId = queue.poll();
            if (targetIds.add(deptId)) {
                queue.addAll(childrenMap.getOrDefault(deptId, Collections.emptyList()));
            }
        }
        // 级联检查：范围内任一部门有在职员工则整体拦截，提示具体部门
        for (Integer deptId : targetIds) {
            Long staffCount = this.deptMapper.countStaffByDeptId(deptId);
            if (staffCount != null && staffCount > 0) {
                return Response.error("部门「" + deptMap.get(deptId).getName() + "」下存在员工，无法删除");
            }
        }
        if (removeByIds(new ArrayList<>(targetIds))) {
            return Response.success();
        }
        return Response.error();
    }

    public ResponseDTO edit(Dept dept) {
        // 编码由系统生成，编辑时一律忽略调用方传入值，避免被封送篡改
        dept.setCode(null);
        // 未传 parentId 时取库中原值来判断是否为子部门（update 会忽略 null 字段，不会覆盖原值）
        Integer parentId = dept.getParentId();
        if (parentId == null) {
            Dept db = getById(dept.getId());
            parentId = db == null ? 0 : db.getParentId();
        }
        // 子部门且传入了完整上下班时间时才重新计算总工时
        if (parentId != null && parentId != 0
                && dept.getMorStartTime() != null && dept.getMorEndTime() != null
                && dept.getAftStartTime() != null && dept.getAftEndTime() != null) {
            dept.setTotalWorkTime(calculateTotalWorkTime(dept));
        }
        QueryWrapper<Dept> queryWrapper = new QueryWrapper();
        queryWrapper.eq("id", dept.getId());
        if (update(dept, queryWrapper) || save(dept)) {
            return Response.success();
        }
        return Response.error();
    }

    /**
     * 查找所有部门
     *
     * @return
     */
    public ResponseDTO queryAll() {
        List<Dept> list = list();
        // 为父级部门设置子部门
        return Response.success(setSubDept(list));
    }

    public ResponseDTO query(Integer id) {
        Dept dept = getById(id);
        if (dept != null) {
            return Response.success(dept);
        }
        return Response.error();
    }

    public ResponseDTO list(Integer current, Integer size, String name) {
        IPage<Dept> config = new Page<>(current, size);
        String searchName = (name == null) ? "" : name;
        IPage<Dept> page = this.deptMapper.listParentDept(config, searchName);
        List<Dept> parentList = page.getRecords();

        if (CollectionUtils.isEmpty(parentList)) {
            Map<String, Object> map = new HashMap<>();
            map.put("pages", page.getPages());
            map.put("total", page.getTotal());
            map.put("list", Collections.emptyList());
            return Response.success(map);
        }

        // 仅提取当前页父部门的 ID 列表
        List<Integer> parentIds = parentList.stream()
                .map(Dept::getId)
                .collect(Collectors.toList());

        // 按需仅查询当前页父部门下属的子部门
        List<Dept> subList = this.list(new LambdaQueryWrapper<Dept>()
                .in(Dept::getParentId, parentIds));

        // 按 parentId 分组 (O(M))
        Map<Integer, List<Dept>> subMap = subList.stream()
                .collect(Collectors.groupingBy(Dept::getParentId));

        // 组装子部门列表并防空
        for (Dept parentDept : parentList) {
            parentDept.setChildren(subMap.getOrDefault(parentDept.getId(), Collections.emptyList()));
        }

        Map<String, Object> map = new HashMap<>();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", parentList);
        return Response.success(map);
    }

    /**
     * 为父级部门设置子部门，使用流来处理数据，并返回父级部门
     *
     * @param list 所有部门列表
     * @return 树形结构后的父级部门列表
     */
    public List<Dept> setSubDept(List<Dept> list) {
        if (CollectionUtils.isEmpty(list)) {
            return Collections.emptyList();
        }
        // 按 parentId 分组
        Map<Integer, List<Dept>> subMap = list.stream()
                .filter(dept -> dept.getParentId() != null && !Objects.equals(dept.getParentId(), 0))
                .collect(Collectors.groupingBy(Dept::getParentId));

        // 筛选父级部门并组装子部门
        List<Dept> parentList = list.stream()
                .filter(dept -> Objects.equals(dept.getParentId(), 0))
                .collect(Collectors.toList());

        for (Dept parentDept : parentList) {
            parentDept.setChildren(subMap.getOrDefault(parentDept.getId(), Collections.emptyList()));
        }
        return parentList;
    }

    // 计算员工每天的上班时间
    public BigDecimal calculateTotalWorkTime(Dept dept) {
        long morDiff = dept.getMorEndTime().getTime() - dept.getMorStartTime().getTime();
        long aftDiff = dept.getAftEndTime().getTime() - dept.getAftStartTime().getTime();
        BigDecimal totalWorkTime = BigDecimal.valueOf((morDiff + aftDiff) / (1000 * 60 * 60.0)); // 此处除数一定要是浮点数类型
        return totalWorkTime;
    }
}
