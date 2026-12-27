# A12 验收

脚本只连接本机回环地址。使用 Python 3.10+，无需第三方包。运行会创建项目、上传课件、发布课程并写入学习记录。使用独立验收库，在线运行会调用配置的模型并产生用量。

## 正式验收

按[部署指南](../../docs/deployment-and-env.md)设置独立的 MySQL、模型及身份密钥。在仓库根目录执行。验收环境需要 OpenAPI 以核对接口数量，生产部署保持关闭。签名密钥只供本地测试签发短期身份，不写入报告。

~~~powershell
$env:SWAGGER_ENABLED = "true"
$env:A12_SIGNING_SECRET = $env:AUTH_SIGNING_SECRET
docker compose up -d --build --wait
python -X utf8 eval/a12-benchmark/run_a12_benchmark.py --base-url http://127.0.0.1:8080 --users 12 --output eval/a12-benchmark/results/live
~~~

默认要求所有指标通过、所有 Mock 关闭，且在本次新建的项目中查到每道题对应的非模拟成功调用数量。真实供应商仍需与部署配置核对。重点检查输出的 latest-report.json 和 latest-report.md，返回码非零表示未通过。服务不可用或任务失败也会覆盖指定目录中的旧结果。

## 离线回归

另开终端，清除 A12_SIGNING_SECRET。运行以下命令启动内存库并开启真实资料、编排、版本与调试模块，保留模拟模型。

~~~powershell
mvn -B -f backend/pom.xml clean package
java -jar backend/app-bootstrap/target/app-bootstrap-0.0.1-SNAPSHOT.jar --server.port=18086 --server.address=127.0.0.1 --teacherai.mock.block2-rag=false --teacherai.mock.block3-chat=false --teacherai.mock.block4-lesson=false --teacherai.mock.block5-runtime=false
~~~

在另一个未配置验收签名的终端执行。

~~~powershell
python -B -m unittest discover -s eval/a12-benchmark
python -X utf8 eval/a12-benchmark/run_a12_benchmark.py --base-url http://127.0.0.1:18086 --users 12 --offline --output eval/a12-benchmark/results/offline
~~~

--offline 仅让模拟模型的本地回归在全部功能指标通过时返回 0。报告中的 passed 始终表示正式验收。

## 判定范围

- 105 份合成课件覆盖文、理、工和 DOCX、PPTX、Markdown。每份必须在 120 秒内就绪。按文档比较解析器返回的章节标题集合和 315 个标注，排除文档总标题，精确率及召回率均需达到 80%。此项衡量显式标题抽取，不能推断无标题课件的语义识别能力。
- 6 道二分查找相关及超纲问答均需业务成功，最慢完整应答不超过 5 秒，规则命中率至少 85%，超纲题必须标记证据不足且无引用。样本量有限，规则命中率不能代替独立人工评审。
- 泛雅清单和 OpenAPI 路径数均至少 10。刷新任务须成功，新脚本 ID 与学生可读版本一致。
- 至少 10 名学生全部完成学习、打断、问答、补讲、提交、续接和刷新。各自使用会话书签，测试选择公开选项并检查判分结果。答错时跳过补讲，答对时正常续接。刷新后核对身份、状态和完整书签。
