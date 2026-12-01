"""List, read, export and triage bug reports sent from the app.

    python manage.py bug_reports                     # newest 30, all statuses but resolved
    python manage.py bug_reports --all --limit 100
    python manage.py bug_reports --show 12           # one report with its context
    python manage.py bug_reports --export reports/   # JSON + screenshots for sharing with the team
    python manage.py bug_reports --set-status 12 resolved
"""
import json
import shutil
from pathlib import Path

from django.core.files.storage import default_storage
from django.core.management.base import BaseCommand, CommandError
from django.utils import timezone

from apps.reports.models import BugReport


def as_dict(report):
    return {
        "id": report.pk, "status": report.status, "created_at": timezone.localtime(report.created_at).isoformat(),
        "user": report.user.username if report.user else None, "room": report.room.name if report.room else None,
        "description": report.description, "screen": report.screen, "source": report.source,
        "failed_task": report.failed_task, "failure_cause": report.failure_cause,
        "app_version": report.app_version, "device": report.device, "os_version": report.os_version,
        "elder_mode": report.elder_mode, "request_id": report.request_id, "screenshot": report.screenshot,
        "recent_events": report.context.get("recent_events", []),
    }


class Command(BaseCommand):
    help = "List, show, export and triage app bug reports."

    def add_arguments(self, parser):
        parser.add_argument("--all", action="store_true", help="include resolved reports")
        parser.add_argument("--limit", type=int, default=30)
        parser.add_argument("--show", type=int, metavar="ID")
        parser.add_argument("--export", metavar="DIR")
        parser.add_argument("--set-status", nargs=2, metavar=("ID", "STATUS"))

    def handle(self, *args, **options):
        reports = BugReport.objects.select_related("user", "room")
        if options["set_status"]:
            pk, status = options["set_status"]
            if status not in dict(BugReport.STATUSES):
                raise CommandError(f"status는 {', '.join(dict(BugReport.STATUSES))} 중 하나입니다.")
            if not reports.filter(pk=pk).update(status=status):
                raise CommandError(f"신고 {pk}번이 없습니다.")
            self.stdout.write(f"신고 {pk}번: {status}")
            return
        if options["show"] is not None:
            report = reports.filter(pk=options["show"]).first()
            if report is None:
                raise CommandError(f"신고 {options['show']}번이 없습니다.")
            self.stdout.write(json.dumps(as_dict(report), ensure_ascii=False, indent=1))
            return
        if not options["all"]:
            reports = reports.exclude(status="resolved")
        reports = list(reports[:options["limit"]])
        if options["export"]:
            self.export(reports, Path(options["export"]))
            return
        for report in reports:
            first_line = report.description.splitlines()[0][:60]
            where = report.screen or "-"
            cause = f" [{report.failed_task}/{report.failure_cause}]" if report.failed_task else ""
            self.stdout.write(f"#{report.pk} {timezone.localtime(report.created_at):%m-%d %H:%M} {report.status:<8} "
                              f"{where}{cause} {'📷 ' if report.screenshot else ''}{first_line}")
        if not reports:
            self.stdout.write("신고가 없습니다.")

    def export(self, reports, folder):
        folder.mkdir(parents=True, exist_ok=True)
        rows = []
        for report in reports:
            row = as_dict(report)
            if report.screenshot and default_storage.exists(report.screenshot):
                target = folder / f"report-{report.pk}{Path(report.screenshot).suffix}"
                with default_storage.open(report.screenshot, "rb") as source, target.open("wb") as output:
                    shutil.copyfileobj(source, output)
                row["screenshot"] = target.name
            rows.append(row)
        (folder / "reports.json").write_text(json.dumps(rows, ensure_ascii=False, indent=1), encoding="utf-8")
        self.stdout.write(f"{len(rows)}건을 {folder}에 저장했습니다.")
