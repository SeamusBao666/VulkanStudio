#if !defined(__STDC_VERSION__) || __STDC_VERSION__ != 201710L
#error Compile this file as C17
#endif

int frame_area(int outer, int inner) {
    return outer * outer - inner * inner;
}
