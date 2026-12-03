package com.qiujie.docs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.qiujie.docs.dto.DocsExportRow;
import com.qiujie.docs.entity.Docs;
import com.qiujie.docs.vo.StaffDocsVO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 文件中心 Mapper（MySQL，sys_docs）。
 * <p>
 * 只承载普通附件；知识库文档在 {@code kb_document}，由 document 模块的 DocumentMapper 负责。
 */
public interface DocsMapper extends BaseMapper<Docs> {

    /**
     * 文件列表：从 sys_docs 出发左连 sys_staff。
     * <p>
     * 连接方向不能反过来：上传者已删除或 staff_id 为空的行仍是有效附件，
     * 以 sys_staff 为左表会被过滤掉，导致列表总数与表行数对不上、坏行在页面上无法删除。
     * 上传者过滤只在真正按上传者搜索时生效，空条件不能过滤掉无上传者的行。</p>
     *
     * <p>按上传时间升序；同一秒内登记的多行再用 id 兜底，保证分页顺序稳定。</p>
     */
    @Select("<script>" +
            "select sd.*,ss.name staff_name from sys_docs sd " +
            "left join sys_staff ss on ss.id = sd.staff_id " +
            "where sd.old_name like concat('%',#{oldName},'%') " +
            "<if test=\"staffName != null and staffName != ''\">" +
            "  and ss.name like concat('%',#{staffName},'%')" +
            "</if>" +
            " order by sd.create_time, sd.id" +
            "</script>")
    IPage<StaffDocsVO> listStaffDocsVO(IPage<StaffDocsVO> config,
                                       @Param("oldName") String oldName,
                                       @Param("staffName") String staffName);

    /**
     * 导出全量附件。列与 {@link DocsExportRow} 对应，不含主键，导出文件可补「上传者id」后导回。
     */
    @Select("select sd.name, sd.old_name oldName, sd.type, sd.size, " +
            "ss.name staffName, sd.create_time createTime, sd.remark " +
            "from sys_docs sd left join sys_staff ss on ss.id = sd.staff_id " +
            "order by sd.create_time, sd.id")
    List<DocsExportRow> listForExport();
}