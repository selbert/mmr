package io.einvoice.platform.documents.entity;

public record Contact(
        String name,
        String phone,
        String email
) {
    public boolean isEmpty() {
        return (name == null || name.isBlank())
                && (phone == null || phone.isBlank())
                && (email == null || email.isBlank());
    }
}
