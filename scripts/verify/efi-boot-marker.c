// QEMU-only boot marker for a synthetic test ISO. No firmware services or disk writes.
unsigned long long efi_main(void *handle, void *table) {
    const char *s = "RUFID-EFI-OK\n";
    while (*s) {
        __asm__ volatile ("outb %0, $0xe9" : : "a" (*s++));
    }
    __asm__ volatile ("outl %0, $0xf4" : : "a" (42));
    return 0;
}
