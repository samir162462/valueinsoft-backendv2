package com.example.valueinsoftbackend.SecurityPack;

import com.example.valueinsoftbackend.Model.User;
import org.springframework.security.core.GrantedAuthority;
import java.util.Collection;

/** Credential and reset state loaded together from the authoritative user row. */
public final class AccountUserDetails extends org.springframework.security.core.userdetails.User {
    private final int userId;
    private final long credentialVersion;
    private final boolean passwordResetRequired;

    public AccountUserDetails(User user, Collection<? extends GrantedAuthority> authorities) {
        super(user.getUserName() + " : " + user.getRole(), user.getUserPassword(), authorities);
        this.userId = user.getUserId();
        this.credentialVersion = user.getCredentialVersion();
        this.passwordResetRequired = user.isPasswordResetRequired();
    }
    public AccountUserDetails(AccountUserDetails previous, String password) {
        super(previous.getUsername(), password, previous.getAuthorities());
        this.userId = previous.userId;
        this.credentialVersion = previous.credentialVersion + 1;
        this.passwordResetRequired = previous.passwordResetRequired;
    }
    public int getUserId() { return userId; }
    public long getCredentialVersion() { return credentialVersion; }
    public boolean isPasswordResetRequired() { return passwordResetRequired; }
}
