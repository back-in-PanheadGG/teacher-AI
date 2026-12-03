# teacher-AI

Vue 3 与 Spring Boot 基础项目框架。

```text
teacher-AI/
├── frontend/       # Vue 3 + Vite，空白应用
├── backend/        # Spring Boot Web MVC，仅启动入口
└── docs/           # 开发文档目录
```

## 环境

- Node.js 24.12+（24.x）与 npm。
- JDK 21。
- Maven 3.6.3+，建议使用 3.9.x。

前端固定使用 Vue 3.5.46、Vite 8.4.1、Vue 插件 6.1.1；后端使用 Spring Boot 4.2.0。

## 启动前端

```bash
cd frontend
npm install
npm run dev
```

访问 `http://localhost:5173`。当前页面为空白，尚未添加页面或业务组件。

```bash
npm run build
npm run preview
```

前端开发服务器将 `/api` 请求代理到 `http://localhost:8080`，便于后续前后端联调。

## 启动后端

```bash
cd backend
mvn spring-boot:run
```

后端监听 `8080`。当前没有 Controller 或业务接口，访问根路径返回 404 属正常现象。

```bash
mvn clean package
java -jar target/teacher-ai-backend-0.0.1-SNAPSHOT.jar
```

## 开发文档

后续文档放入 [docs/](docs/README.md)。本次只初始化框架，不引入教学、AI、数据库、登录、示例页面或业务代码。

依赖版本参考 [Vue 官方发布](https://github.com/vuejs/core/releases/tag/v3.5.46)、[Vite 官方发布](https://github.com/vitejs/vite/releases/tag/v8.4.1)与 [Spring Boot 官方文档](https://docs.spring.io/spring-boot/4.2/system-requirements.html)。

