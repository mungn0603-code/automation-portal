import { CloseOutlined } from '@ant-design/icons'
import { Button, ConfigProvider, Drawer, Layout, Menu, Select } from 'antd'
import type { MenuProps, ThemeConfig } from 'antd'
import { Link, useLocation } from 'react-router'

import type { UserRole } from '../../types/user'

type AppSidebarProps = {
  isMobile: boolean
  isOpen: boolean
  onClose: () => void
  role?: UserRole
  isOrgLeader: boolean
  selectedBusiness: string
  onBusinessChange: (business: string) => void
  businessOptions: { value: string; label: string }[]
}

const menuItems = [
  { key: '/', label: <Link to="/">홈</Link> },
  { key: '/tasks', label: <Link to="/tasks">과정별 할 일</Link> },
  { key: '/ask', label: <Link to="/ask">물어보기</Link> },
  { key: '/documents', label: <Link to="/documents">문서</Link> },
  { key: '/notices', label: '공지', disabled: true },
  { key: '/education', label: '교육', disabled: true },
] satisfies MenuProps['items']

const adminMenuItems = [
  { key: '/admin/courses', label: <Link to="/admin/courses">과정·담당 배정</Link> },
  { key: '/admin/users', label: <Link to="/admin/users">사용자와 승인</Link> },
  { key: '/admin/task-templates', label: <Link to="/admin/task-templates">할 일 템플릿</Link> },
  { key: '/admin/documents', label: <Link to="/admin/documents">문서 업로드</Link> },
  { key: '/admin/questions', label: <Link to="/admin/questions">물어보기 관리</Link> },
  { key: '/admin/import', label: <Link to="/admin/courses/import">과정 가져오기</Link> },
  { key: '/admin/service-tokens', label: '서비스 토큰 관리', disabled: true },
  { key: '/admin/config', label: '설정 내보내기 & 가져오기', disabled: true },
  { key: '/admin/settings', label: '설정', disabled: true },
] satisfies MenuProps['items']

const sidebarTheme: ThemeConfig = {
  components: {
    Menu: {
      itemHeight: 39,
      itemMarginInline: 0,
      itemMarginBlock: 2,
      itemPaddingInline: 12,
      itemBorderRadius: 8,
    },
    Select: { controlHeight: 37 },
  },
}

export default function AppSidebar({
  isMobile,
  isOpen,
  onClose,
  role,
  isOrgLeader,
  selectedBusiness,
  onBusinessChange,
  businessOptions,
}: AppSidebarProps) {
  const { pathname } = useLocation()
  const selectedMenuKey = pathname.startsWith('/documents') ? '/documents' : pathname
  const selectedAdminKey = pathname === '/admin/courses/import' ? '/admin/import'
    : pathname.startsWith('/admin/courses') ? '/admin/courses'
    : pathname.startsWith('/admin/task-templates') ? '/admin/task-templates' : pathname

  const visibleAdminItems = adminMenuItems.filter((item) => {
    if (role === 'ADMIN') return true
    if (isOrgLeader) return item.key === '/admin/users'
    return false
  })

  const sidebarContent = (
    <ConfigProvider theme={sidebarTheme}>
      <div className="flex flex-col gap-[2px] px-md py-5">
        <div className="relative flex items-start">
          <Link
            to="/"
            onClick={onClose}
            className="flex min-w-0 flex-1 items-center justify-center pt-xxs pb-sm"
          >
            <img
              src={`${import.meta.env.BASE_URL}images/logo.svg`}
              alt="멋피스 홈"
              width={144}
              height={36}
              className="h-auto w-[144px] max-w-full"
            />
          </Link>
          {isMobile && (
            <Button
              type="text"
              aria-label="메뉴 닫기"
              className="absolute top-0 right-0"
              icon={<CloseOutlined />}
              onClick={onClose}
            />
          )}
        </div>
        <label
          htmlFor="sidebar-business"
          className="pt-xs pl-xs text-caption font-medium text-(--ant-color-text-tertiary)"
        >
          사업
        </label>
        <Select
          id="sidebar-business"
          aria-label="사업 선택"
          className="w-full"
          value={selectedBusiness}
          onChange={onBusinessChange}
          options={businessOptions}
        />
        <nav aria-label="페이지 이동">
          <div className="pt-xs pl-xs text-caption font-medium text-(--ant-color-text-tertiary)">
            메뉴
          </div>
          <Menu
            mode="inline"
            inlineIndent={12}
            selectedKeys={[selectedMenuKey]}
            items={menuItems}
            onClick={onClose}
            className="border-e-0"
          />
          {visibleAdminItems.length > 0 && (
            <>
              <div className="mt-[2px] border-0 border-t border-solid border-(--ant-color-border-secondary) pt-xs pl-xs text-caption font-medium text-(--ant-color-text-tertiary)">
                {role === 'ADMIN' ? '관리자' : '리더'}
              </div>
              <Menu
                mode="inline"
                inlineIndent={12}
                selectedKeys={[selectedAdminKey]}
                items={visibleAdminItems}
                onClick={onClose}
                className="border-e-0"
              />
            </>
          )}
        </nav>
      </div>
    </ConfigProvider>
  )

  return (
    <>
      {!isMobile && (
        <Layout.Sider
          width={256}
          theme="light"
          className="max-h-svh overflow-y-auto border-0 border-e border-solid border-(--ant-color-border-secondary) bg-(--ant-color-bg-container)"
        >
          {sidebarContent}
        </Layout.Sider>
      )}
      <Drawer
        title="메뉴"
        placement="left"
        size={296}
        open={isMobile && isOpen}
        onClose={onClose}
        closeIcon={false}
        afterOpenChange={(open) => {
          if (!open) onClose()
        }}
        classNames={{
          header: 'sr-only',
          body: 'bg-(--ant-color-bg-container) p-0',
          wrapper: 'max-w-full',
        }}
      >
        {isMobile && sidebarContent}
      </Drawer>
    </>
  )
}
