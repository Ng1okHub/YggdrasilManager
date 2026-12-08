/* SPDX-License-Identifier: GPL-2.0-or-later */
#ifndef YGGDRASIL_CA_PATHS_H
#define YGGDRASIL_CA_PATHS_H

#include "yggdrasil.h"

static inline int ygg_ca_equal(const char *a, const char *b)
{
    while (*a && *a == *b) {
        a++;
        b++;
    }
    return *a == *b;
}

static inline const char *ygg_ca_under(const char *path, const char *dir)
{
    while (*dir) {
        if (*path++ != *dir++)
            return 0;
    }
    return *path == '/' ? path + 1 : 0;
}

static inline int ygg_ca_filename_valid(const char *name)
{
    unsigned int i;
    unsigned int digits = 0;

    for (i = 0; i < 8; i++) {
        if (!((name[i] >= '0' && name[i] <= '9') ||
              (name[i] >= 'a' && name[i] <= 'f')))
            return 0;
    }
    if (name[8] != '.' || name[9] < '0' || name[9] > '9')
        return 0;
    if (name[9] == '0' && name[10])
        return 0;
    for (i = 9; name[i]; i++) {
        if (name[i] < '0' || name[i] > '9' || ++digits > 10)
            return 0;
    }
    return 1;
}

static inline int ygg_ca_path_valid(const char *path)
{
    unsigned int i;
    unsigned int start = 1;

    if (path[0] != '/')
        return 0;
    for (i = 1; i < YGG_CA_PATH_MAX; i++) {
        if (!path[i] || path[i] == '/') {
            unsigned int len = i - start;

            if (!len || (len == 1 && path[start] == '.') ||
                (len == 2 && path[start] == '.' && path[start + 1] == '.'))
                return 0;
            if (!path[i])
                return 1;
            start = i + 1;
        }
    }
    return 0;
}

static inline int ygg_ca_rule_valid(const struct ygg_ca_rule *rule)
{
    const char *name;

    if (!ygg_ca_path_valid(rule->virtual_path) ||
        !ygg_ca_path_valid(rule->backing_path))
        return 0;
    name = ygg_ca_under(rule->virtual_path, YGG_CA_SYSTEM_DIR);
    if (!name)
        name = ygg_ca_under(rule->virtual_path, YGG_CA_APEX_DIR);
    if (!name || !ygg_ca_filename_valid(name))
        return 0;
    if (ygg_ca_equal(rule->backing_path, YGG_CA_SYSTEM_DIR) ||
        ygg_ca_equal(rule->backing_path, YGG_CA_APEX_DIR) ||
        ygg_ca_under(rule->backing_path, YGG_CA_SYSTEM_DIR) ||
        ygg_ca_under(rule->backing_path, YGG_CA_APEX_DIR))
        return 0;
    return 1;
}

#endif
