"""Rebuild the two fictional A03 examples packaged by Spring Boot. No access to a running tenant."""
from pathlib import Path
import csv
import openpyxl
from openpyxl.comments import Comment
from openpyxl.styles import Alignment, Font, PatternFill, Border, Side
from openpyxl.utils import get_column_letter
from openpyxl.worksheet.datavalidation import DataValidation

TEMPLATES=Path(__file__).resolve().parents[1]/"backend"/"src"/"main"/"resources"/"templates"
HEADER=("employeeNo","name","departmentCode","jobCode","regionCode","language","managerNo","deviceCodes")
EXAMPLES=(
    ("000301","周宁（示例）","SERVICE","ENGINEER","CN","zh","lead","C200-A,C200-B"),
    ("000302","Alex Park","SERVICE","ENGINEER","EU","en","lead","C200-B"),
    ("000303","中村 葵","SERVICE","ENGINEER","JP","ja","lead","M500-S"),
)
GUIDE=(
    ("工号","必填，整列用文本。每个工号在企业内唯一，最多 50 字。"),
    ("姓名","必填，最多 80 字。使用工作中可识别的姓名。"),
    ("部门编码","必填，须有该部门管理权。示例 SERVICE 为售后技术部，DOC 为技术资料组。"),
    ("岗位编码","必填。示例 ENGINEER 为售后工程师，EDITOR 为技术文档工程师。"),
    ("地区编码","示例 CN 为中国，EU 为欧洲，JP 为日本。请按企业内启用的字典填写。"),
    ("工作语言","示例 zh 为简体中文，en 为英语，ja 为日语。未登记时无法按工作语言匹配发放。"),
    ("直属主管工号","使用文本工号。示例 lead 仅适用于本地样本企业，不能填本人，也不能形成循环。"),
    ("服务机型","多个编码用半角逗号隔开。示例 C200-A、C200-B 与 M500-S 为三个独立机型。"),
)
NAVY="192744"
INDIGO="394ACB"
INK="31415E"


def decorate(cell, text_color=INK, bg="FFFFFF", *, bold=False, size=11):
    cell.font=Font(name="Arial",size=size,bold=bold,color=text_color)
    cell.fill=PatternFill("solid",fgColor=bg)
    cell.alignment=Alignment(vertical="center",wrap_text=True,indent=1)


def make():
    TEMPLATES.mkdir(exist_ok=True,parents=True)
    with (TEMPLATES/"members.csv").open("w",encoding="utf-8-sig",newline="") as out:
        csv.writer(out).writerows((HEADER,*EXAMPLES))
    book=openpyxl.Workbook()
    book.properties.creator="序澜"
    book.properties.title="人员导入模板与填写说明"
    sheet=book.active
    sheet.title="人员导入"
    sheet.sheet_properties.tabColor=INDIGO
    sheet.freeze_panes="B2"
    sheet.sheet_view.showGridLines=False
    sheet.sheet_view.zoomScale=90
    sheet.row_dimensions[1].height=33
    for col,(key,width,(label,help_text)) in enumerate(zip(HEADER,[18,23,24,19,19,17,20,31],GUIDE),1):
        dim=sheet.column_dimensions[get_column_letter(col)]
        dim.width=width
        dim.number_format="@"
        cell=sheet.cell(1,col,key)
        decorate(cell,"FFFFFF",NAVY,bold=True)
        cell.comment=Comment(label+"\n"+help_text+"\n蓝色内容可编辑，导入前删除或替换三行示例。","序澜")
        cell.comment.width=300
        cell.comment.height=115
    # Keep the sheet small. Beyond the first 20 visible rows the column's text format still applies.
    for row in range(2,22):
        sheet.row_dimensions[row].height=26
        for col in range(1,9):
            cell=sheet.cell(row,col,EXAMPLES[row-2][col-1] if row<=4 else None)
            cell.number_format="@"
            decorate(cell,"2146B0","EFF4FF" if row<=4 else ("F7F9FD" if row%2==0 else "FFFFFF"))
            cell.border=Border(bottom=Side(style="thin", color="E1E8F5"))
    choices=DataValidation(type="list",formula1='"zh,en,ja"',allow_blank=True,showErrorMessage=False)
    choices.promptTitle="企业工作语言"
    choices.prompt="示例企业启用 zh、en、ja。请按本企业字典填写。"
    choices.showInputMessage=True
    sheet.add_data_validation(choices)
    choices.add("F2:F1001")
    sheet.print_title_rows="1:1"
    sheet.sheet_properties.pageSetUpPr.fitToPage=True
    sheet.page_setup.orientation="landscape"
    sheet.page_setup.fitToWidth=1
    sheet.page_setup.fitToHeight=0
    info=book.create_sheet("填写说明")
    info.sheet_view.showGridLines=False
    info.sheet_properties.tabColor="168579"
    info.freeze_panes="A5"
    for col,width in (("A",25),("B",22),("C",82)):
        info.column_dimensions[col].width=width
    def note(index,text,fg,bg,size=11,bold=False):
        info.merge_cells(start_row=index,start_column=1,end_row=index,end_column=3)
        decorate(info.cell(index,1,text),fg,bg,size=size,bold=bold)
        info.row_dimensions[index].height=39
    note(1,"序澜   /   成员批量导入指南","FFFFFF",NAVY,16,True)
    note(2,"只导入首个工作表。从第 2 行开始填写蓝色输入区，替换或删除 3 行虚构示例。请保留第 1 行表头。","2146B0","EFF4FF",11,True)
    note(3,"每次最多 1,000 条。工号和主管工号均按文本保存。请勿填写密码、激活凭据或个人证件号。",INK,"F1F5F9")
    for col,label in enumerate(("导入表头","含义","填写规则与示例"),1):
        decorate(info.cell(4,col,label),"FFFFFF",INDIGO,bold=True)
    info.row_dimensions[4].height=27
    for row,(key,(label,description)) in enumerate(zip(HEADER,GUIDE),5):
        for col,value in enumerate((key,label,description),1):
            decorate(info.cell(row,col,value),INK, "F4F7FC" if row%2 else "FFFFFF",bold=col==1)
        info.row_dimensions[row].height=43
    note(13,"先预检再确认。创建模式下相同工号且内容一致会显示无变化，冲突行会阻止整表写入。", "0A6758","EAF8F5",11,True)
    note(14,"更新前请核对变更。空的地区、语言、主管和机型通常保留原绑定。离职和清空机型请在成员详情办理。",INK,"F4F7FC")
    note(15,"字段和限制来自平台 A03 与导入服务。示例字典取自虚构企业 HAILAN，使用时请替换为当前企业已启用的编码。",INK,"F4F7FC")
    info.sheet_properties.pageSetUpPr.fitToPage=True
    info.page_setup.orientation="landscape"
    info.page_setup.fitToWidth=1
    info.page_setup.fitToHeight=1
    book.save(TEMPLATES/"members.xlsx")
    book.close()


if __name__=="__main__":
    make()
