把余量检查和扣座放在同一条 SQL 里，让数据库在修改目标行时检查条件。

```sql
UPDATE teaching_class
SET remaining = remaining - 1
WHERE id = 42 AND remaining > 0
RETURNING remaining;
```

在 PostgreSQL 默认的读已提交隔离级别下，小夏先更新了这一行。小林更新同一行时需要等待。若小夏提交，小林会对更新后的行重新检查条件，余量为零，语句没有返回行。

**换一个结局。** 若小夏回滚，余量仍为 1。小林可以扣座，返回一行，行里的数字是 0。注意区分“返回一行零”和“没有返回行”。
