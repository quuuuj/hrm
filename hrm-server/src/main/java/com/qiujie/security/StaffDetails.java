package com.qiujie.security;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collection;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class StaffDetails implements UserDetails, Serializable {


    @Serial
    private static final long serialVersionUID = 1L;

    private String username;
    private String password;
    private Collection<? extends GrantedAuthority> authorities;
    private boolean accountNonExpired;
    private boolean accountNonLocked;
    private boolean credentialsNonExpired;
    private boolean enabled;

    /**
     * 员工 id。JWT 过滤器和登录流程都会从 token claims 里填入，
     * 供只读接口判断「请求的是不是自己的数据」时使用，不必再按工号查库。
     */
    private Integer staffId;

    /**
     * 兼容不含员工 id 的构造方式（仅持有权限、不关心身份的场景）
     */
    public StaffDetails(String username, String password,
                        Collection<? extends GrantedAuthority> authorities,
                        boolean accountNonExpired, boolean accountNonLocked,
                        boolean credentialsNonExpired, boolean enabled) {
        this(username, password, authorities, accountNonExpired, accountNonLocked,
                credentialsNonExpired, enabled, null);
    }
}
