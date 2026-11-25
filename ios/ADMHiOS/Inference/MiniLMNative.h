#pragma once
#include <stdbool.h>
#ifdef __cplusplus
extern "C" {
#endif
bool ADMHEncodeText(const char *modelPath, const char *tokenizerPath, const char *text, bool fullContent, float *result);
#ifdef __cplusplus
}
#endif
