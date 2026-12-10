import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import './styles/tokens.css'
import './styles/agent.css'
import App from './App.vue'

const app = createApp(App)
app.use(ElementPlus)
app.mount('#app')
