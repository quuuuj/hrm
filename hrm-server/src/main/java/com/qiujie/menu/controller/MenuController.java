package com.qiujie.menu.controller;

import com.qiujie.common.dto.Response;
import com.qiujie.common.dto.ResponseDTO;
import com.qiujie.common.enums.BusinessStatusEnum;
import com.qiujie.menu.entity.Menu;
import com.qiujie.menu.service.MenuService;
import com.qiujie.security.StaffDetails;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;


/**
 * <p>
 * 前端控制器
 * </p>
 *
 * @author qiujie
 * @since 2022-02-28
 */
@RestController
@RequestMapping("/menu")
public class MenuController {

    /**
     * 读取他人菜单树 / 权限集合所需的权限：菜单与角色管理页面都要用到菜单数据
     */
    private static final String[] MENU_READ_AUTHORITIES = {
            "permission:menu:list", "permission:menu:search", "permission:menu:edit",
            "permission:menu:enable", "permission:role:list", "permission:role:set_menu"
    };

    @Autowired
    private MenuService menuService;

    @Operation(summary = "新增")
    @PostMapping
    @PreAuthorize("hasAnyAuthority('permission:menu:add')")
    public ResponseDTO add(@RequestBody Menu menu) {
        return this.menuService.add(menu);
    }

    @Operation(summary = "逻辑删除")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('permission:menu:delete')")
    public ResponseDTO deleteById(@PathVariable Integer id) {
        return this.menuService.delete(id);
    }

    @Operation(summary = "编辑更新")
    @PutMapping
    @PreAuthorize("hasAnyAuthority('permission:menu:edit','permission:menu:enable')")
    public ResponseDTO edit(@RequestBody Menu menu) {
        return this.menuService.edit(menu);
    }

    @Operation(summary = "查询")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('permission:menu:list','permission:menu:search','permission:menu:edit','permission:menu:enable')")
    public ResponseDTO query(@PathVariable Integer id) {
        return this.menuService.query(id);
    }


    @Operation(summary = "分页条件查询")
    @GetMapping
    @PreAuthorize("hasAnyAuthority('permission:menu:list','permission:menu:search')")
    public ResponseDTO list(@RequestParam(defaultValue = "1") Integer current, @RequestParam(defaultValue = "10") Integer size, String name) {
        return this.menuService.list(current, size, name);
    }

    @Operation(summary = "查询所有")
    @GetMapping("/all")
    @PreAuthorize("hasAnyAuthority('permission:menu:list','permission:menu:search','permission:role:list','permission:role:set_menu')")
    public ResponseDTO queryAll() {
        return this.menuService.queryAll();
    }

    @Operation(summary = "获取员工的菜单")
    @GetMapping("/staff/{id}")
    public ResponseDTO queryByStaffId(@PathVariable Integer id, Authentication authentication) {
        // 登录后前端会用本人 id 拉取菜单树，因此只放行「本人」或具备菜单管理权限的账号
        if (!isSelfOrMenuAdmin(id, authentication)) {
            return Response.error(BusinessStatusEnum.FORBIDDEN);
        }
        return this.menuService.queryByStaffId(id);
    }

    @Operation(summary = "查询权限")
    @GetMapping("/permission/{id}")
    public ResponseDTO queryPermission(@PathVariable Integer id, Authentication authentication) {
        if (!isSelfOrMenuAdmin(id, authentication)) {
            return Response.error(BusinessStatusEnum.FORBIDDEN);
        }
        return this.menuService.queryPermission(id);
    }

    /**
     * 允许读取自己的菜单/权限，或持有任一菜单管理相关权限
     */
    private boolean isSelfOrMenuAdmin(Integer staffId, Authentication authentication) {
        if (authentication == null) {
            return false;
        }
        if (authentication.getPrincipal() instanceof StaffDetails staffDetails
                && staffId.equals(staffDetails.getStaffId())) {
            return true;
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(authority -> Arrays.asList(MENU_READ_AUTHORITIES).contains(authority));
    }
}