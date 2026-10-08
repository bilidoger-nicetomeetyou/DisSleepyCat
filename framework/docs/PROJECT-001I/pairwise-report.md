# PROJECT-001I D / pairwise 报告

## D4 负向验证

人为构造一对互为反向的规则（`regex_present(P)` + `regex_absent(P)`，同一文件），静态层**必须**报出。

```
人为互为反向的规则对 -> 已被静态层检测
```

## 静态层：真实门禁中的互为反向规则对

共 **0** 对。

未发现互为反向的规则对 —— 现有规则集内部自洽。

## 动态层：意外伴随触发

共采集 **289** 条规则的变异，整门禁翻转集合如下。「伴随触发」是**人工审阅提示**，不是失败。

| 门禁 | 规则 | check | 自身被捕获 | 伴随触发的规则数 | 伴随触发的规则 |
|---|---|---|---|---|---|
| GATE-11 | G11-071 | constant_present | 是 | 4 | G11-011, G11-012, G11-014, G11-072 |
| GATE-11 | G11-070 | regex_absent | 是 | 3 | G11-011, G11-012, G11-014 |
| GATE-11 | G11-072 | regex_absent | 是 | 3 | G11-011, G11-012, G11-014 |
| GATE-11 | G11-091 | proto_rpc_absent | 是 | 3 | G11-010, G11-011, G11-014 |
| GATE-11 | G11-040 | regex_absent | 是 | 2 | G11-010, G11-011 |
| GATE-12 | G11-100 | regex_present | 是 | 2 | G11-103, G12-040 |
| GATE-12 | G11-101 | regex_present | 是 | 2 | G11-103, G12-040 |
| GATE-12 | G11-105 | regex_present | 是 | 2 | G11-103, G12-040 |
| GATE-12 | G11-106 | regex_present | 是 | 2 | G11-103, G12-040 |
| GATE-12 | G11-107 | regex_present | 是 | 2 | G11-103, G12-040 |
| GATE-12 | G11-108 | regex_present | 是 | 2 | G11-103, G12-040 |
| GATE-12 | G11-109 | regex_present | 是 | 2 | G11-103, G12-040 |
| GATE-12 | G11-102 | regex_present | 是 | 2 | G11-104, G12-040 |
| GATE-01 | G01-012 | field_absent | 是 | 1 | G01-013 |
| GATE-03 | G03-001 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-002 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-003 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-004 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-005 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-006 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-007 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-008 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-009 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-010 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-011 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-012 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-013 | yaml_key_equals | 是 | 1 | G03-014 |
| GATE-03 | G03-016 | regex_absent | 是 | 1 | G03-014 |
| GATE-04 | G04-002 | regex_absent | 是 | 1 | G04-010 |
| GATE-04 | G04-005 | yaml_key_equals | 是 | 1 | G04-010 |
| GATE-04 | G04-006 | yaml_key_equals | 是 | 1 | G04-010 |
| GATE-04 | G04-007 | yaml_key_equals | 是 | 1 | G04-010 |
| GATE-07 | G07-121 | constant_present | 是 | 1 | G07-120 |
| GATE-07 | G07-122 | constant_present | 是 | 1 | G07-120 |
| GATE-07 | G07-123 | constant_present | 是 | 1 | G07-120 |
| GATE-10 | G11-121 | constant_present | 是 | 1 | G11-120 |
| GATE-10 | G11-122 | constant_present | 是 | 1 | G11-120 |
| GATE-10 | G11-123 | constant_present | 是 | 1 | G11-120 |
| GATE-10 | G11-124 | constant_present | 是 | 1 | G11-120 |
| GATE-10 | G11-125 | constant_present | 是 | 1 | G11-120 |
| GATE-11 | G11-010 | protoc_compile | 是 | 1 | G11-011 |
| GATE-11 | G11-011 | buf_lint | 是 | 1 | G11-030 |
| GATE-11 | G11-020 | lock_covers_glob | 是 | 1 | G11-011 |
| GATE-11 | G11-061 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-073 | lock_covers_glob | 是 | 1 | G11-014 |
| GATE-11 | G11-080 | constant_present | 是 | 1 | G11-014 |
| GATE-11 | G11-081 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-082 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-083 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-084 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-090 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-092 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-093 | regex_present | 是 | 1 | G11-014 |
| GATE-11 | G11-130 | run_script | 是 | 1 | G11-014 |
| GATE-11 | G11-140 | run_script | 是 | 1 | G11-014 |
| GATE-12 | G12-001 | lock_covers_glob | 是 | 1 | G12-040 |
| GATE-12 | G12-002 | lock_digest | 是 | 1 | G12-040 |
| GATE-12 | G12-003 | lock_digest | 是 | 1 | G12-040 |
| GATE-12 | G12-010 | lock_covers_glob | 是 | 1 | G12-040 |
| GATE-12 | G12-011 | lock_covers_glob | 是 | 1 | G12-040 |
| GATE-12 | G12-020 | lock_covers_glob | 是 | 1 | G12-040 |
| GATE-12 | G12-021 | lock_digest | 是 | 1 | G12-040 |
| GATE-12 | G12-030 | lock_covers_glob | 是 | 1 | G12-040 |
| GATE-12 | G12-041 | constant_present | 是 | 1 | G12-040 |
| GATE-12 | G12-042 | constant_present | 是 | 1 | G12-040 |
| GATE-12 | G11-103 | lock_digest | 是 | 1 | G12-040 |
| GATE-12 | G11-104 | lock_digest | 是 | 1 | G12-040 |
| GATE-01 | G01-001 | constant_present | 是 | 0 | （无） |
| GATE-01 | G01-002 | regex_present | 是 | 0 | （无） |
| GATE-01 | G01-003 | regex_present | 是 | 0 | （无） |
| GATE-01 | G01-004 | regex_present | 是 | 0 | （无） |
| GATE-01 | G01-005 | field_absent | 是 | 0 | （无） |
| GATE-01 | G01-006 | regex_present | 是 | 0 | （无） |
| GATE-01 | G01-007 | regex_present | 是 | 0 | （无） |
| GATE-01 | G01-008 | constant_present | 是 | 0 | （无） |
| GATE-01 | G01-009 | constant_present | 是 | 0 | （无） |
| GATE-01 | G01-010 | constant_present | 是 | 0 | （无） |
| GATE-01 | G01-011 | constant_present | 是 | 0 | （无） |
| GATE-01 | G01-013 | regex_absent | 是 | 0 | （无） |
| GATE-02 | G02-001 | constant_present | 是 | 0 | （无） |
| GATE-02 | G02-002 | field_absent | 是 | 0 | （无） |
| GATE-02 | G02-005 | field_absent | 是 | 0 | （无） |
| GATE-02 | G02-003 | lock_digest | 是 | 0 | （无） |
| GATE-02 | G02-010 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-011 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-012 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-013 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-014 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-015 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-016 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-017 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-018 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-02 | G02-019 | regex_absent | 是 | 0 | （无） |
| GATE-02 | G02-020 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-02 | G02-021 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-02 | G02-022 | regex_absent | 是 | 0 | （无） |
| GATE-02 | G02-030 | field_absent | 是 | 0 | （无） |
| GATE-02 | G02-031 | field_absent | 是 | 0 | （无） |
| GATE-02 | G02-032 | field_absent | 是 | 0 | （无） |
| GATE-02 | G02-033 | field_absent | 是 | 0 | （无） |
| GATE-02 | G02-034 | regex_absent | 是 | 0 | （无） |
| GATE-02 | G02-035 | constant_present | 是 | 0 | （无） |
| GATE-02 | G02-036 | regex_present | 是 | 0 | （无） |
| GATE-02 | G02-040 | regex_present | 是 | 0 | （无） |
| GATE-02 | G02-041 | regex_absent | 是 | 0 | （无） |
| GATE-02 | G02-042 | field_absent | 是 | 0 | （无） |
| GATE-02 | G02-050 | message_present | 是 | 0 | （无） |
| GATE-02 | G02-051 | regex_present | 是 | 0 | （无） |
| GATE-02 | G02-060 | run_script | 是 | 0 | （无） |
| GATE-02 | G02-061 | lock_digest | 是 | 0 | （无） |
| GATE-02 | G02-062 | lock_digest | 是 | 0 | （无） |
| GATE-02 | G02-063 | lock_digest | 是 | 0 | （无） |
| GATE-02 | G02-064 | lock_digest | 是 | 0 | （无） |
| GATE-03 | G03-014 | lock_digest | 是 | 0 | （无） |
| GATE-03 | G03-015 | regex_absent | 是 | 0 | （无） |
| GATE-04 | G04-001 | regex_absent | 是 | 0 | （无） |
| GATE-04 | G04-003 | regex_absent | 是 | 0 | （无） |
| GATE-04 | G04-004 | regex_present | 是 | 0 | （无） |
| GATE-04 | G04-008 | regex_absent | 是 | 0 | （无） |
| GATE-04 | G04-009 | regex_absent | 是 | 0 | （无） |
| GATE-04 | G04-010 | run_script | 是 | 0 | （无） |
| GATE-05 | G05-001 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-002 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-003 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-004 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-010 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-011 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-020 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-021 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-022 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-030 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-031 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-032 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-033 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-040 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-041 | regex_absent | 是 | 0 | （无） |
| GATE-05 | G05-050 | constant_present | 是 | 0 | （无） |
| GATE-05 | G05-051 | regex_present | 是 | 0 | （无） |
| GATE-05 | G05-052 | constant_present | 是 | 0 | （无） |
| GATE-05 | G05-053 | constant_present | 是 | 0 | （无） |
| GATE-05 | G05-060 | run_script | 是 | 0 | （无） |
| GATE-05 | G05-070 | regex_present | 是 | 0 | （无） |
| GATE-05 | G05-071 | regex_absent | 是 | 0 | （无） |
| GATE-06 | G06-001 | regex_absent | 是 | 0 | （无） |
| GATE-06 | G06-002 | regex_absent | 是 | 0 | （无） |
| GATE-06 | G06-003 | regex_absent | 是 | 0 | （无） |
| GATE-06 | G06-004 | regex_absent | 是 | 0 | （无） |
| GATE-06 | G06-005 | regex_absent | 是 | 0 | （无） |
| GATE-06 | G06-010 | field_absent | 是 | 0 | （无） |
| GATE-06 | G06-011 | field_absent | 是 | 0 | （无） |
| GATE-06 | G06-012 | regex_present_raw | 是 | 0 | （无） |
| GATE-06 | G06-013 | regex_present | 是 | 0 | （无） |
| GATE-06 | G06-020 | constant_present | 是 | 0 | （无） |
| GATE-06 | G06-021 | constant_present | 是 | 0 | （无） |
| GATE-06 | G06-022 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-06 | G06-023 | regex_present_raw | 是 | 0 | （无） |
| GATE-06 | G06-030 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-06 | G06-031 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-06 | G06-032 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-06 | G06-033 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-06 | G06-034 | field_absent | 是 | 0 | （无） |
| GATE-06 | G06-040 | regex_present | 是 | 0 | （无） |
| GATE-06 | G06-041 | regex_present | 是 | 0 | （无） |
| GATE-06 | G06-042 | regex_present | 是 | 0 | （无） |
| GATE-06 | G06-043 | regex_present | 是 | 0 | （无） |
| GATE-06 | G06-044 | constant_present | 是 | 0 | （无） |
| GATE-06 | G06-045 | constant_present | 是 | 0 | （无） |
| GATE-06 | G06-050 | regex_present_raw | 是 | 0 | （无） |
| GATE-06 | G06-051 | message_present | 是 | 0 | （无） |
| GATE-06 | G06-052 | proto_rpc_present | 是 | 0 | （无） |
| GATE-07 | G07-001 | regex_absent | 是 | 0 | （无） |
| GATE-07 | G07-002 | regex_absent | 是 | 0 | （无） |
| GATE-07 | G07-003 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-004 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-005 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-006 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-007 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-008 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-009 | regex_absent | 是 | 0 | （无） |
| GATE-07 | G07-010 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-011 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-012 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-020 | proto_enum_present | 是 | 0 | （无） |
| GATE-07 | G07-021 | proto_enum_present | 是 | 0 | （无） |
| GATE-07 | G07-022 | proto_enum_present | 是 | 0 | （无） |
| GATE-07 | G07-023 | regex_absent | 是 | 0 | （无） |
| GATE-07 | G07-024 | regex_absent | 是 | 0 | （无） |
| GATE-07 | G07-030 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-07 | G07-031 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-07 | G07-032 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-07 | G07-033 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-034 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-040 | field_absent | 是 | 0 | （无） |
| GATE-07 | G07-041 | field_absent | 是 | 0 | （无） |
| GATE-07 | G07-042 | field_absent | 是 | 0 | （无） |
| GATE-07 | G07-043 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-044 | field_absent | 是 | 0 | （无） |
| GATE-07 | G07-050 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-051 | regex_present | 是 | 0 | （无） |
| GATE-07 | G07-052 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-060 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-061 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-062 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-063 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-064 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-065 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-066 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-070 | proto_field_present | 是 | 0 | （无） |
| GATE-07 | G07-071 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-07 | G07-120 | run_script | 是 | 0 | （无） |
| GATE-08 | G08-001 | constant_present | 是 | 0 | （无） |
| GATE-08 | G08-002 | constant_present | 是 | 0 | （无） |
| GATE-08 | G08-003 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-08 | G08-004 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-08 | G08-005 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-08 | G08-006 | field_absent | 是 | 0 | （无） |
| GATE-08 | G08-010 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-08 | G08-011 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-08 | G08-012 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-08 | G08-013 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-08 | G08-014 | proto_enum_value_absent | 是 | 0 | （无） |
| GATE-08 | G08-015 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-08 | G08-016 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-08 | G08-017 | regex_absent | 是 | 0 | （无） |
| GATE-08 | G08-020 | regex_absent | 是 | 0 | （无） |
| GATE-08 | G08-021 | regex_absent | 是 | 0 | （无） |
| GATE-08 | G08-030 | constant_present | 是 | 0 | （无） |
| GATE-08 | G08-031 | constant_present | 是 | 0 | （无） |
| GATE-08 | G08-032 | field_absent | 是 | 0 | （无） |
| GATE-08 | G08-040 | constant_present | 是 | 0 | （无） |
| GATE-08 | G08-050 | message_present | 是 | 0 | （无） |
| GATE-08 | G08-051 | proto_rpc_present | 是 | 0 | （无） |
| GATE-09 | G09-001 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-002 | regex_present | 是 | 0 | （无） |
| GATE-09 | G09-003 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-004 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-005 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-006 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-007 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-010 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-011 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-012 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-013 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-014 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-020 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-021 | regex_present | 是 | 0 | （无） |
| GATE-09 | G09-030 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-09 | G09-031 | regex_present | 是 | 0 | （无） |
| GATE-09 | G09-032 | regex_absent | 是 | 0 | （无） |
| GATE-09 | G09-033 | regex_absent | 是 | 0 | （无） |
| GATE-09 | G09-040 | regex_absent | 是 | 0 | （无） |
| GATE-09 | G09-041 | regex_absent | 是 | 0 | （无） |
| GATE-09 | G09-050 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-051 | field_absent | 是 | 0 | （无） |
| GATE-09 | G09-052 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-060 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-061 | constant_present | 是 | 0 | （无） |
| GATE-09 | G09-062 | proto_rpc_absent | 是 | 0 | （无） |
| GATE-10 | G10-001 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-002 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-003 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-004 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-005 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-010 | regex_present | 是 | 0 | （无） |
| GATE-10 | G10-011 | regex_present | 是 | 0 | （无） |
| GATE-10 | G10-020 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-021 | regex_absent | 是 | 0 | （无） |
| GATE-10 | G10-030 | proto_rpc_present | 是 | 0 | （无） |
| GATE-10 | G10-031 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-032 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-033 | proto_rpc_present | 是 | 0 | （无） |
| GATE-10 | G10-040 | proto_rpc_present | 是 | 0 | （无） |
| GATE-10 | G10-041 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-050 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-051 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-060 | constant_present | 是 | 0 | （无） |
| GATE-10 | G10-061 | regex_present | 是 | 0 | （无） |
| GATE-10 | G10-062 | constant_present | 是 | 0 | （无） |
| GATE-10 | G11-120 | run_script | 是 | 0 | （无） |
| GATE-11 | G11-001 | toolchain_version | 是 | 0 | （无） |
| GATE-11 | G11-002 | toolchain_version | 是 | 0 | （无） |
| GATE-11 | G11-012 | lock_digest | 是 | 0 | （无） |
| GATE-11 | G11-013 | lock_digest | 是 | 0 | （无） |
| GATE-11 | G11-014 | lock_digest | 是 | 0 | （无） |
| GATE-11 | G11-030 | run_script | 是 | 0 | （无） |
| GATE-11 | G11-050 | lock_digest | 是 | 0 | （无） |
| GATE-11 | G11-051 | run_script | 是 | 0 | （无） |
| GATE-11 | G11-060 | regex_present | 是 | 0 | （无） |
| GATE-12 | G12-040 | run_script | 是 | 0 | （无） |

