package com.qiujie.menu.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.qiujie.menu.entity.Menu;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

/**
 * <p>
 * Mapper 接口
 * </p>
 *
 * @author qiujie
 * @since 2022-02-28
 */
public interface MenuMapper extends BaseMapper<Menu> {

    @Select("""
            select distinct pm.* from per_menu pm\s
            left join per_role_menu prm on pm.id = prm.menu_id\s
            left join per_role pr on prm.role_id = pr.id\s
            left join per_staff_role psr on pr.id = psr.role_id where psr.staff_id = #{id} and pm.status = 1 and pm.level < 2 and pm.is_deleted = 0 and pr.is_deleted = 0""")
    List<Menu> queryByStaffId(@Param("id") Integer id);


    /**
     * 查询当前员工的权限
     * @param id 员工id
     */
    @Select("""
            select distinct pm.* from per_menu pm\s
            left join per_role_menu prm on pm.id = prm.menu_id\s
            left join per_role pr on prm.role_id = pr.id\s
            left join per_staff_role psr on pr.id = psr.role_id where psr.staff_id = #{id} and pm.status = 1 and pm.level > 0 and pm.is_deleted = 0 and pr.is_deleted = 0""")
    List<Menu> queryPermission(@Param("id") Integer id);

    /**
     * 物理清除指向一组菜单的角色授权。
     * <p>
     * 删除菜单时同步调用：失去了菜单的授权行既无法在界面上展示，也无法通过
     * 「分配权限」重新提交（后端会因菜单不存在整体拒绝），留着只会让权限永久生效。
     * </p>
     *
     * @param menuIds 菜单 id 集合，不能为空
     * @return 删除行数
     */
    @Delete("""
            <script>
            delete from per_role_menu where menu_id in
            <foreach collection="menuIds" item="menuId" open="(" separator="," close=")">#{menuId}</foreach>
            </script>
            """)
    int deleteRoleMenuByMenuIds(@Param("menuIds") Collection<Integer> menuIds);

}