inline thread_local int *x{};
void a() { x = 0; }
a();
int b() { return !!x; }
b()
