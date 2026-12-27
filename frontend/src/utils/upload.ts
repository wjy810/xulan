import { formatFileSize } from '@/utils/format';
import type { FileRef, StorageSummary } from '@/types/domain';

export const READING_ACCEPT = '.pdf,.png,.jpg,.jpeg,.mp4';
export const SOURCE_ACCEPT = READING_ACCEPT + ',.docx,.xlsx,.pptx';
export const fileLimits = '文档和图片不超过 100 MB，MP4 不超过 500 MB';

export function fileIssue(file: File, reading: boolean, limits?: StorageSummary | null): string {
  const ext = file.name.slice(file.name.lastIndexOf('.')).toLowerCase();
  const accepted = (reading ? READING_ACCEPT : SOURCE_ACCEPT).split(',');
  if (!accepted.includes(ext))
    return reading
      ? '阅读件请选择 PDF、PNG、JPEG 或 MP4。'
      : '仅支持 PDF、PNG、JPEG、MP4、DOCX、XLSX、PPTX。';
  if (!file.size) return '文件为空，请重新选择。';
  const cap =
    ext === '.mp4'
      ? (limits?.videoLimit ?? 500 * 1024 * 1024)
      : (limits?.documentLimit ?? 100 * 1024 * 1024);
  return file.size > cap
    ? '超过单件上限 ' +
        formatFileSize(cap) +
        '，超出 ' +
        formatFileSize(file.size - cap) +
        '。请减小文件后重试。'
    : '';
}

export function uploadResult(file: FileRef): string {
  const hints = [];
  if (file.duplicate) hints.push('内容相同，已复用存储空间');
  if (file.differentContent) hints.push('同名文件内容不同，已单独保存，原文件保持不变');
  if (!hints.length) hints.push(file.previewable ? '可用作阅读件' : '仅可作为工作源稿');
  return hints.join('。');
}
