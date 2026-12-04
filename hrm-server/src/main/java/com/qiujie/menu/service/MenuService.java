package com.qiujie.menu.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.menu.entity.Menu;
import com.qiujie.menu.mapper.MenuMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.*;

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

    @Autowired
    private MenuMapper menuMapper;


    public ResponseDTO add(Menu menu) {
        if (save(menu)) {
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


    public ResponseDTO edit(Menu menu) {
        if (updateById(menu)) {
            return Response.success();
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
     * 查找所有菜单
     *
     * @return
     */
    public ResponseDTO queryAll() {
        List<Menu> list = list(new QueryWrapper<Menu>().eq("status",1));
        // 为父级菜单设置子菜单
        // 一级菜单
        List<Menu> firstList = list.stream().parallel()
                .filter(menu -> menu.getLevel() == 0).toList();
        for (Menu firstMenu : firstList) {
            // 二级菜单
            List<Menu> secondList = list.stream().parallel()
                    .filter(menu -> Objects.equals(menu.getParentId(), firstMenu.getId())).toList();
            firstMenu.setChildren(secondList);
            for (Menu secondMenu : secondList) {
                // 权限点
                List<Menu> thirdList = list.stream().parallel()
                        .filter(menu -> Objects.equals(menu.getParentId(), secondMenu.getId())).toList();
                secondMenu.setChildren(thirdList);
            }
        }
        return Response.success(firstList);
    }


    public ResponseDTO list(Integer current, Integer size, String name) {
        IPage<Menu> config = new Page<>(current, size);
        QueryWrapper<Menu> wrapper = new QueryWrapper<>();
        if (StringUtils.hasText(name)) {
            wrapper.like("name", name);
        }
        wrapper.eq("level", 0);
        IPage<Menu> page = page(config, wrapper);
        List<Menu> list = list(new QueryWrapper<Menu>().ne("level", 0));
        // 菜单
        List<Menu> firstList = page.getRecords();
        for (Menu firstMenu : firstList) {
            // 设置子菜单
            List<Menu> secondList = list.stream().filter(menu -> Objects.equals(menu.getParentId(), firstMenu.getId())).toList();
            firstMenu.setChildren(secondList);
            for (Menu secondMenu : secondList) {
                // 设置子菜单
                List<Menu> thirdList = list.stream().filter(menu -> Objects.equals(menu.getParentId(), secondMenu.getId())).toList();
                secondMenu.setChildren(thirdList);
            }
        }
        // 将响应数据填充到map中
        Map map = new HashMap();
        map.put("pages", page.getPages());
        map.put("total", page.getTotal());
        map.put("list", firstList);
        return Response.success(map);
    }

    public ResponseDTO queryByStaffId(Integer id) {
        List<Menu> list = this.menuMapper.queryByStaffId(id);
        // 一级菜单
        List<Menu> firstList = list.stream().parallel()
                .filter(menu -> menu.getLevel() == 0).toList();
        for (Menu firstMenu : firstList) {
            // 二级菜单
            List<Menu> secondList = list.stream().parallel()
                    .filter(menu -> Objects.equals(menu.getParentId(), firstMenu.getId())).toList();
            firstMenu.setChildren(secondList);
        }
        return Response.success(firstList);
    }


    public ResponseDTO queryPermission(Integer id){
        return Response.success(this.menuMapper.queryPermission(id));
    }
}




