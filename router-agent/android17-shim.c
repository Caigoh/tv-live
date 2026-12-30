typedef void (*sighandler_t)(int);
extern sighandler_t bsd_signal(int, sighandler_t);
sighandler_t signal(int signum, sighandler_t handler) {
    return bsd_signal(signum, handler);
}
typedef int (*dl_cb)(void *, unsigned long, void *);
int dl_iterate_phdr(int (*cb)(void *, unsigned long, void *), void *data) {
    (void)cb; (void)data;
    return 0;
}

/* API17 没有 getauxval；ring 用它读取 ARM HWCAP。直接解析内核提供的 /proc/self/auxv。 */
extern int open(const char *, int, ...);
extern int read(int, void *, unsigned long);
extern int close(int);
unsigned long getauxval(unsigned long type) {
    int fd = open("/proc/self/auxv", 0);
    if (fd < 0) return 0;
    unsigned int buf[2];
    unsigned long val = 0;
    while (read(fd, buf, sizeof(buf)) == (int)sizeof(buf)) {
        if (buf[0] == 0) break;
        if (buf[0] == (unsigned int)type) { val = buf[1]; break; }
    }
    close(fd);
    return val;
}
