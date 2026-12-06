package com.qiujie.staff.service;

import cn.hutool.core.util.StrUtil;
import com.qiujie.staff.mapper.StaffMapper;
import com.qiujie.staff.vo.StaffDeptVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * 安全上下文工具类，提供当前登录用户信息的便捷访问
 *
 * @author qiujie
 */
@Component
public class SecurityUtil {

    @Autowired
    private StaffMapper staffMapper;

    /**
     * 获取当前登录操作人的员工ID
     *
     * @return 员工ID，未登录时返回 null
     */
    public Integer getCurrentOperatorId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !StrUtil.isNotBlank(authentication.getName())) {
            return null;
        }
        StaffDeptVO staffDeptVO = this.staffMapper.queryByCode(authentication.getName());
        return staffDeptVO == null ? null : staffDeptVO.getId();
    }

    /**
     * 判断当前登录人是否持有指定权限字符。
     * 供「本人即可操作、跨人操作才需权限」的接口做追加判断，避免为个人操作另设权限码。
     *
     * @param authority 权限字符，如 performance:leave:list
     * @return 持有该权限返回 true
     */
    public boolean hasAuthority(String authority) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getAuthorities() == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(granted -> authority.equals(granted.getAuthority()));
    }
}
