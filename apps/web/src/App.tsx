import { useState } from 'react'
import AppProvider from './providers/AppProvider'
import AuthProvider from './providers/AuthProvider'
import AppRouter from './router'
import { darkTheme, lightTheme } from './styles/theme'

function App() {
  const [isDark, setIsDark] = useState(() => {
    try {
      return localStorage.getItem('automation-portal-theme') === 'dark'
    } catch {
      return false
    }
  })
  const currentTheme = isDark ? darkTheme : lightTheme

  function changeTheme(isDark: boolean) {
    setIsDark(isDark)
    try {
      localStorage.setItem('automation-portal-theme', isDark ? 'dark' : 'light')
    } catch {
      return
    }
  }

  return (
    <AppProvider themeConfig={currentTheme}>
      <AuthProvider>
        <AppRouter isDark={isDark} onThemeChange={changeTheme} />
      </AuthProvider>
    </AppProvider>
  )
}

export default App
