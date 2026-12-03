<template>
  <div class="manage">
    <el-dialog
      title="编辑"
      :visible.sync="editForm.isShow"
    >
      <el-form label-width="100px" :model="editForm.formData" size="mini">
        <el-form-item label="备注" label-width="140px" style="width:450px" prop="remark">
          <el-input type="textarea"
                    placeholder="请输入"
                    v-model.trim="editForm.formData.remark"
                    :autosize="{ minRows: 2, maxRows: 4}"
                    maxlength="100"
                    show-word-limit/>
        </el-form-item>
      </el-form>

      <div slot="footer" class="dialog-footer">
        <el-button @click="editForm.isShow = false">取消</el-button>
        <el-button type="primary" @click="confirmEdit">确定</el-button>
      </div>
    </el-dialog>

    <div style="margin-bottom: 10px">
      <!-- 通用Excel导入 -->
      <el-upload v-permission="['system:docs:import']" :action="importApi" :headers="headers" :with-credentials="true" accept=".xlsx" :show-file-list="false" :multiple="false"
                 :on-success="handleImportSuccess"
                 :on-error="handleImportError"
                 :before-upload="beforeImport"
                 style="display:inline-block;">
        <el-button type="success" size="mini">
          导入 <i class="el-icon-bottom"></i>
        </el-button>
      </el-upload>
      <el-button v-permission="['system:docs:export']" type="warning" size="mini" @click="handleExport" style="margin-left: 10px">
        导出 <i class="el-icon-top"></i>
      </el-button>
      <!-- 大文件/普通文件分片上传 -->
      <ChunkedImportBtn
        v-permission="['system:docs:upload']"
        scope="DOCS"
        :complete-api="docsUploadApi"
        label="上传文件"
        accept="*/*"
        style="margin-left: 10px"
        @success="handleUploadSuccess"
      />
      <el-popconfirm
        style="margin-left: 10px"
        confirm-button-text="确定"
        cancel-button-text="我再想想"
        icon="el-icon-info"
        icon-color="red"
        title="你确定删除吗？"
        @confirm="handleDeleteBatch"
      >
        <el-button v-permission="['system:docs:delete']" type="danger" size="mini" slot="reference">
          批量删除 <i class="el-icon-remove-outline"></i>
        </el-button>
      </el-popconfirm>
    </div>

    <!------------- 搜索 ---------------------->
    <div class="manage-header">
      <el-form label-width="auto" :model="searchForm.formData"
               :inline="true" size="mini">
        <el-form-item label="原名称" prop="oldName">
          <el-input
            placeholder="请输入文件原名称"
            v-model.trim="searchForm.formData.oldName"
            prefix-icon="el-icon-search"
          />
        </el-form-item>
        <el-form-item label="上传者" prop="staffName">
          <el-input
            placeholder="请输入上传者"
            v-model.trim="searchForm.formData.staffName"
            prefix-icon="el-icon-search"
          />
        </el-form-item>
        <el-form-item>
          <el-button v-permission="['system:docs:search']" type="primary" @click="search" size="mini">搜索 <i class="el-icon-search"/></el-button>
          <el-button type="danger" @click="reset" size="mini">重置 <i class="el-icon-refresh-left"/></el-button>
        </el-form-item>
      </el-form>
    </div>
    <!------------------ 数据表格 ---------------->
    <div class="common-table">
      <el-table
        ref="table"
        :data="table.tableData"
        height="85%"
        border
        stripe
        row-key="id"
        fit
        :header-cell-style="{background: '#eef1f6',color: '#606266',
        textAlign:'center',fontWeight:'bold',borderWidth:'3px'}"
        @selection-change="handleSelectionChange"
      >
        <el-table-column type="selection" width="50" align="center"/>
        <el-table-column prop="oldName" label="文件名称" min-width="220" align="center" fixed/>
        <el-table-column prop="type" label="类型" min-width="80" align="center"/>
        <el-table-column prop="size" label="大小(KB)" min-width="90" align="center"/>
        <el-table-column prop="staffName" label="上传者" min-width="100" align="center"/>
        <el-table-column prop="createTime" label="上传时间" min-width="150" align="center"/>
        <el-table-column prop="remark" label="备注" min-width="150" align="center"/>
        <el-table-column label="操作" width="220" fixed="right" align="center">
          <template slot-scope="scope">
            <el-button v-permission="['system:docs:edit']" size="mini" type="primary" @click="handleEdit(scope.row)">
              编辑
            </el-button>
            <el-popconfirm
              style="margin-left:10px;margin-right:10px"
              confirm-button-text="确定"
              cancel-button-text="我再想想"
              icon="el-icon-info"
              icon-color="red"
              title="你确定删除吗？"
              @confirm="handleDelete(scope.row.id)">
              <el-button v-permission="['system:docs:delete']" size="mini" type="danger" slot="reference">
                删除
              </el-button>
            </el-popconfirm>
            <el-button v-permission="['system:docs:download']" size="mini" type="warning" @click="handleDownload(scope.row)">
              下载
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-pagination
        class="pager"
        layout="total,sizes,prev,pager,next,jumper"
        :page-size="table.pageConfig.size ? table.pageConfig.size : 10"
        :page-sizes="[5, 10, 15, 20]"
        :total="table.pageConfig.total"
        :current-page.sync="table.pageConfig.current"
        @size-change="handleSizeChange"
        @current-change="handleCurrentChange"
      ></el-pagination>
    </div>
  </div>
</template>
<script>
import {
  deleteBatch,
  del, download,
  edit, exp,
  getImportApi,
  list,
  getCompleteApi
} from '@/api/docs'
import ChunkedImportBtn from '@/components/ChunkedImportBtn'
import { mapGetters } from 'vuex'
import { write } from '@/utils/docs'

export default {
  name: 'Docs',
  components: { ChunkedImportBtn },
  data () {
    return {
      editForm: {
        isShow: false,
        formData: {}
      },
      searchForm: {
        formData: {}
      },
      table: {
        tableData: [],
        pageConfig: {
          total: 10, // 记录总数
          current: 1, // 起始页
          size: 10 // 每页展示的记录数
        }
      },
      ids: []
    }
  },
  computed: {
    ...mapGetters(['staff', 'token']),
    headers () {
      return this.token ? { Authorization: 'Bearer ' + this.token } : {}
    },
    importApi () {
      return getImportApi()
    },
    docsUploadApi () {
      return getCompleteApi()
    }
  },
  watch: {
    'table.tableData': function () {
      this.doLayout()
    }
  },
  methods: {
    handleExport () {
      const filename = '文件信息表'
      exp(filename).then(response => {
        write(response, filename + '.xlsx')
      })
    },
    handleDownload (row) {
      download(row.name).then(response => {
        write(response, row.oldName)
      })
    },
    doLayout () {
      this.$nextTick(() => {
        if (this.$refs.table) {
          this.$refs.table.doLayout()
        }
      })
    },
    handleDelete (id) {
      del(id).then(
        response => {
          if (response.code === 200) {
            this.$message.success('删除成功！')
            this.loading()
          } else {
            this.$message.error('删除失败！')
          }
        }
      )
    },
    handleDeleteBatch () {
      deleteBatch(this.ids).then(response => {
        if (response.code === 200) {
          this.$message.success('批量删除成功！')
          this.loading()
        } else {
          this.$message.error('批量删除失败！')
        }
      })
    },
    handleEdit (row) {
      this.editForm.isShow = true
      this.editForm.formData = Object.assign({}, row)
    },
    confirmEdit () {
      edit(this.editForm.formData).then((response) => {
        if (response.code === 200) {
          this.$message.success('修改成功！')
          this.editForm.isShow = false
          this.loading()
        } else {
          this.$message.error('修改失败！')
        }
      })
    },
    search () {
      this.loading()
    },
    reset () {
      this.searchForm.formData = {}
      this.loading()
    },
    handleSizeChange (size) {
      this.table.pageConfig.size = size
      this.loading()
    },
    handleCurrentChange (current) {
      this.table.pageConfig.current = current
      this.loading()
    },
    handleSelectionChange (list) {
      this.ids = list.map(item => item.id)
    },
    loading () {
      list({
        current: this.table.pageConfig.current,
        size: this.table.pageConfig.size,
        oldName: this.searchForm.formData.oldName,
        staffName: this.searchForm.formData.staffName
      }).then(response => {
        if (response.code === 200) {
          this.table.tableData = response.data.list
          this.table.pageConfig.total = response.data.total
        } else {
          this.$message.error(response.message)
        }
      })
    },
    /** 上传前预检：格式与大小，避免把必然被后端拒绝的文件传上去 */
    beforeImport (file) {
      if (!/\.xlsx$/i.test(file.name)) {
        this.$message.error('仅支持 .xlsx 格式，请将文件另存为 xlsx 后重试')
        return false
      }
      if (file.size > 20 * 1024 * 1024) {
        this.$message.error('文件超过 20MB，请拆分后再导入')
        return false
      }
      return true
    },
    /**
     * 导入结果：合法行已入库，跳过行由 failedCount / errors 回报。
     * 部分失败按 warning 提示并弹出明细，避免用户以为全部导入成功。
     */
    handleImportSuccess (response) {
      if (response.code !== 200) {
        this.$message.error(response.message || '数据导入失败')
        return
      }
      const result = response.data || {}
      const successCount = result.successCount || 0
      const failedCount = result.failedCount || 0
      if (failedCount > 0) {
        this.$message({
          type: 'warning',
          duration: 5000,
          message: `导入完成：成功 ${successCount} 条，跳过 ${failedCount} 条`
        })
        this.showImportErrors(result.errors)
      } else {
        this.$message.success(`成功导入 ${successCount} 条`)
      }
      this.loading()
    },
    /** el-upload 的 error 里是 axios 错误，后端 message 在 response.data */
    handleImportError (err) {
      let message = '数据导入失败'
      try {
        const body = JSON.parse(err.message)
        message = body.message || message
      } catch (e) {
        // 非 JSON 响应，保留默认文案
      }
      this.$message.error(message)
    },
    /** 弹出跳过行明细；后端只回传前若干条，齐了就不再截断提示 */
    showImportErrors (errors) {
      if (!errors || errors.length === 0) return
      const rows = errors
        .map(item => `第 ${item.rowNum} 行：${this.escapeHtml(item.message)}`)
        .join('<br/>')
      this.$alert(rows, '跳过的行', {
        dangerouslyUseHTMLString: true,
        confirmButtonText: '知道了'
      })
    },
    /** 明细来自后端，转义后再拼 HTML，避免把单元格内容当成标签渲染 */
    escapeHtml (text) {
      return String(text == null ? '' : text)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
    },
    handleUploadSuccess () {
      this.loading()
      this.$message.success('上传成功！')
    }
  },
  created () {
    this.loading()
  }
}
</script>
<style scoped>
.manage {
  height: 100%;
}
.manage-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
}
.common-table {
  position: relative;
  height: calc(100% - 130px);
}
.pager {
  position: absolute;
  bottom: 0;
  right: 20px;
}
</style>
