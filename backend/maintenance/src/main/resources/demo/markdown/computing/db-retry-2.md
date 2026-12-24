同一学生在同一个教学班只保留一条有效选课记录。假设退课会移除该行，两个标识都不能为空。可以让数据库检查这条规则。

```sql
ALTER TABLE enrollment ADD CONSTRAINT one_seat
  UNIQUE (student_id, class_id);
```

小夏在两个窗口同时提交，两个事务都可能在最初查询时看不到记录。唯一约束会挡住重复写入。若先扣了座，发生冲突时应回滚包含扣座的整个事务。

**检查另一种写法。** 如果插入用了 `ON CONFLICT DO NOTHING`，零行插入也不会抛错。此时直接提交会保留多扣的名额，必须检查受影响行数。
