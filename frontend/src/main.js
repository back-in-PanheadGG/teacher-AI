import { createApp } from 'vue'
import {
  ElButton, ElDialog, ElDrawer, ElDropdown, ElDropdownItem, ElDropdownMenu,
  ElEmpty, ElForm, ElFormItem, ElIcon, ElInput, ElLoading, ElOption, ElProgress,
  ElRadioButton, ElRadioGroup, ElSegmented, ElSelect, ElTag, ElUpload,
} from 'element-plus'
import 'katex/dist/katex.min.css'
import './styles/tokens.css'
import './styles/agent.css'
import App from './App.vue'

const app = createApp(App)
for (const component of [
  ElButton, ElDialog, ElDrawer, ElDropdown, ElDropdownItem, ElDropdownMenu,
  ElEmpty, ElForm, ElFormItem, ElIcon, ElInput, ElOption, ElProgress,
  ElRadioButton, ElRadioGroup, ElSegmented, ElSelect, ElTag, ElUpload,
]) app.component(component.name, component)
app.use(ElLoading)
app.mount('#app')
