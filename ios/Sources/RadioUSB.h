// SPDX-License-Identifier: MIT
#pragma once
#include <stdint.h>
#include <stddef.h>
typedef struct K10Port K10Port;
K10Port *k10_open(int32_t *error);
int k10_read(K10Port *port, uint8_t *bytes);
int k10_write(K10Port *port, const uint8_t *bytes, int count);
void k10_close(K10Port *port);
