package com.qiujie.city.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.qiujie.city.entity.City;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * <p>
 *  Mapper 接口
 * </p>
 *
 * @author qiujie
 * @since 2022-03-23
 */
public interface CityMapper extends BaseMapper<City> {

    /**
     * 统计该城市下仍在册的参保记录数，用于删除前的引用检查。
     * <p>
     * 刻意写在城市侧而不是引用五险一金模块的 Mapper：两个模块若互相 import，
     * 模块间依赖就形成了环（ArchUnit 规则会拦截）。这里只需要一个计数。
     * </p>
     *
     * @param id 城市id
     * @return 未逻辑删除的参保记录数
     */
    @Select("select count(*) from soc_insurance where city_id = #{id} and is_deleted = 0")
    long countActiveInsurance(@Param("id") Integer id);

    /**
     * 统计同名城市数量（含逻辑删除）。
     * <p>
     * 城市名是员工参保配置归属的唯一依据，导入按名称匹配城市，重名会让导入写入错的配置，
     * 因此新增、编辑与导入都要挡掉重名。{@code excludeId} 用于编辑时排除自身。
     * </p>
     */
    @Select("select count(*) from soc_city where name = #{name} and (#{excludeId} is null or id != #{excludeId})")
    long countByName(@Param("name") String name, @Param("excludeId") Integer excludeId);
}
